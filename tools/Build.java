import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

/** Shared Java 8+ offline build for the two launchers. Never packaged in RowBind. */
public final class Build {
    private static final String PKG = "io.github.chrislee0.rowbind.";
    private static final Path ROOT = Paths.get("");
    private static final Path ADAPTER = Paths.get("rowbind-mssql");
    private static final String TIME = Instant.now().toString();

    public static void main(String[] args) throws Exception {
        String mode = args.length == 0 ? "core" : args[0];
        if (args.length > 1 || !("core".equals(mode) || "all".equals(mode)))
            throw new IllegalArgumentException("Usage: build [core|all]");
        boolean sources = "true".equalsIgnoreCase(System.getenv("BUILD_SOURCES"));
        String version = version(ROOT);
        String driver = null;
        if ("all".equals(mode)) {
            if (!version.equals(version(ADAPTER))) throw new IOException("Module versions must match");
            driver = System.getenv("MSSQL_JDBC_JAR");
            if (driver == null || driver.isEmpty() || !Files.isRegularFile(Paths.get(driver)))
                throw new IOException("Set MSSQL_JDBC_JAR to an existing Java 8 SQL Server JDBC driver JAR");
            try (JarFile jar = new JarFile(driver)) {
                if (jar.getEntry("com/microsoft/sqlserver/jdbc/SQLServerBulkCopy.class") == null)
                    throw new IOException("Missing SQLServerBulkCopy in MSSQL_JDBC_JAR");
            }
        }
        Path output = Files.createDirectories(Paths.get("target","dist",mode));
        Path work = Files.createTempDirectory(Paths.get("target"),"offline-");
        try {
            Path stage = Files.createDirectory(work.resolve("dist"));
            Path tmp = Files.createDirectory(work.resolve("tmp"));
            List<String> sums = new ArrayList<>();
            Path core = module(ROOT,"rowbind",version,work,"","RowBindTest");
            sums.add(checksum(core));
            if (sources) sums.add(checksum(standaloneSources(stage, work, null)));
            if (driver != null) {
                Path sql = module(ADAPTER,"rowbind-mssql",version,work,
                        core+File.pathSeparator+driver,"mssql.AdapterChecks");
                sums.add(checksum(sql));
                if (sources) sums.add(checksum(standaloneSources(stage, work, driver)));
            }
            Files.delete(tmp); // Tests must close and remove their temporary files.
            Files.write(stage.resolve("SHA256SUMS"),(String.join("\n",sums)+"\n").getBytes(StandardCharsets.US_ASCII));
            // Publish only after every requested module has passed its tests.
            try (DirectoryStream<Path> old = Files.newDirectoryStream(output, p -> p.getFileName().toString().startsWith("rowbind-") && (p.toString().endsWith(".jar") || p.getFileName().toString().endsWith("-standalone-sources.zip")))) {
                for (Path file : old) if (Files.isRegularFile(file)) Files.delete(file);
            }
            try (DirectoryStream<Path> artifacts = Files.newDirectoryStream(stage)) {
                for (Path file : artifacts)
                    Files.move(file,output.resolve(file.getFileName()),StandardCopyOption.REPLACE_EXISTING);
            }
            System.out.println("Built "+output.toAbsolutePath());
            sums.forEach(System.out::println);
        } finally {
            for (Path file : paths(work,true)) Files.deleteIfExists(file);
        }
    }

    /** Merge production source trees at package root; reject collisions and compile the merged tree. */
    private static Path standaloneSources(Path stage, Path work, String driver) throws Exception {
        String name = driver == null ? "rowbind" : "rowbind-mssql";
        Path merged = Files.createDirectory(work.resolve(name+"-standalone-sources"));
        for (Path module : driver == null ? Collections.singletonList(ROOT) : Arrays.asList(ROOT, ADAPTER)) {
            Path source = module.resolve("src/main/java");
            for (Path file : paths(source,false)) {
                if (!Files.isRegularFile(file) || !file.toString().endsWith(".java")) continue;
                Path dest = merged.resolve(source.relativize(file));
                Files.createDirectories(dest.getParent());
                Files.copy(file,dest); // Fail on duplicate package paths instead of silently overwriting.
            }
        }
        Path classes = Files.createDirectory(work.resolve(name+"-standalone-classes"));
        compile(merged,classes,driver == null ? classes.toString() : driver);
        Path zip = stage.resolve(name+"-standalone-sources.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (Path file : paths(merged,false)) {
                if (Files.isRegularFile(file))
                    zipFile(out,file,merged.relativize(file).toString().replace(File.separatorChar,'/'));
            }
            zipFile(out,ROOT.resolve("LICENSE"),"LICENSE");
            if (Files.isRegularFile(ROOT.resolve("NOTICE"))) zipFile(out,ROOT.resolve("NOTICE"),"NOTICE");
        }
        return zip;
    }

    private static void zipFile(ZipOutputStream out, Path file, String name) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        Files.copy(file,out);
        out.closeEntry();
    }

    private static String version(Path module) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        String version = XPathFactory.newInstance().newXPath().evaluate("/project/version",
                factory.newDocumentBuilder().parse(module.resolve("pom.xml").toFile())).trim();
        if (!version.matches("[A-Za-z0-9][A-Za-z0-9_.-]*")) throw new IOException("Invalid POM version");
        return version;
    }

    private static Path module(Path module, String name, String version, Path work, String deps,
                               String suite) throws Exception {
        Path classes = Files.createDirectory(work.resolve(name));
        Path tests = Files.createDirectory(work.resolve(name+"-tests"));
        Path jar = work.resolve("dist").resolve(name+"-"+version+".jar");
        compile(module.resolve("src/main/java"),classes,deps.isEmpty() ? classes.toString() : deps);
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.putValue("Manifest-Version","1.0");
        attributes.putValue("Implementation-Title",name);
        attributes.putValue("Implementation-Version",version);
        attributes.putValue("Build-Time",TIME);
        String sha = System.getenv("GITHUB_SHA");
        attributes.putValue("Build-Commit",sha != null && sha.matches("[0-9a-fA-F]{7,64}") ? sha : "unknown");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar),manifest)) {
            for (Path file : paths(classes,false)) {
                if (!Files.isRegularFile(file)) continue;
                out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace(File.separatorChar,'/')));
                Files.copy(file,out);
                out.closeEntry();
            }
        }
        String cp = jar.toString() + (deps.isEmpty() ? "" : File.pathSeparator+deps);
        compile(module.resolve("src/test/java"),tests,cp);
        String java = Paths.get(System.getProperty("java.home"),"bin",
                File.separatorChar=='\\' ? "java.exe" : "java").toString();
        ProcessBuilder test = new ProcessBuilder(java,"-Xmx32m","-Djava.io.tmpdir="+work.resolve("tmp").toAbsolutePath(),
                "-cp",tests+File.pathSeparator+cp,PKG+suite);
        test.environment().remove("ROWBIND_SQLSERVER_TEST_URL");
        if (test.inheritIO().start().waitFor()!=0) throw new IOException(name+" tests failed");
        return jar;
    }

    private static void compile(Path source, Path dest, String classpath) throws IOException {
        List<String> args = new ArrayList<>(Arrays.asList("-encoding","UTF-8","-proc:none",
                "-classpath",classpath,"-d",dest.toString()));
        if (!"1.8".equals(System.getProperty("java.specification.version")))
            Collections.addAll(args,"--release","8");
        for (Path path : paths(source,false)) if (path.toString().endsWith(".java")) args.add(path.toString());
        if (ToolProvider.getSystemJavaCompiler()==null) throw new IOException("A full JDK is required");
        if (ToolProvider.getSystemJavaCompiler().run(null,null,null,args.toArray(new String[0]))!=0)
            throw new IOException("Compilation failed in "+source);
    }

    private static List<Path> paths(Path root, boolean reverse) throws IOException {
        List<Path> result = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(root)) { paths.forEach(result::add); }
        Collections.sort(result);
        if (reverse) Collections.reverse(result);
        return result;
    }

    private static String checksum(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] data = new byte[8192];
            int n;
            while ((n=input.read(data))!=-1) digest.update(data,0,n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT,"%02x",b & 255));
        return hex+"  "+path.getFileName();
    }
}
