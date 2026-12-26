package io.github.chrislee0.rowbind;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;

/** Fixed fixture only. Compare emitted row, cell type and ASCII value checksums.
 * Does not accept general user input. Never used in the library. */
public final class TokenProbe {
    static long stax(InputStream input) throws Exception {
        XMLStreamReader xml=Xml.factory().createXMLStreamReader(input);
        long hash=1;
        try {
            while(xml.hasNext()) {
                int event=xml.next();
                if (event==XMLStreamConstants.START_ELEMENT) {
                    String tag=xml.getLocalName();
                    if (tag.equals("row")) hash=hash*31+1;
                    if (tag.equals("c")) {
                        String type=xml.getAttributeValue(null,"t");
                        hash=hash*31+(type==null ? 2 : type.equals("s") ? 3 : 4);
                    }
                } else if (event==XMLStreamConstants.CHARACTERS) {
                    char[] text=xml.getTextCharacters();
                    for(int i=xml.getTextStart(),n=i+xml.getTextLength();i<n;i++) hash=hash*31+text[i];
                }
            }
        } finally { xml.close(); }
        return hash;
    }
    static long fixtureTokens(InputStream input) throws Exception {
        byte[] block=new byte[32768], tag=new byte[128];
        int count, pos=-1;
        long hash=1;
        while ((count=input.read(block))>=0) for(int i=0;i<count;i++) {
            byte c=block[i];
            if (c<0 || c=='&') throw new AssertionError("Expected unescaped ASCII");
            if (c=='<') pos=0;
            else if(c=='>') {
                if (pos==3 && tag[0]=='r' && tag[1]=='o' && tag[2]=='w') hash=hash*31+1;
                if (tag[0]=='c') hash=hash*31+(pos==1 ? 2 : tag[5]=='s' ? 3 : 4);
                pos=-1;
            } else if (pos>=0) tag[pos++]=c;
            else hash=hash*31+c;
        }
        return hash;
    }
    public static void main(String[] args) throws Exception {
        Path path=Files.createTempFile("tokens",".xlsx");
        try {
            Fixtures.workbook(path,3000,false,"",80);
            try (ZipFile zip=new ZipFile(path.toFile())) {
                long expected=0;
                for(boolean specialized:new boolean[]{false,true}) {
                    long[] times=new long[5];
                    for(int i=-3;i<5;i++) {
                        long start=System.nanoTime();
                        try(InputStream input=new BufferedInputStream(zip.getInputStream(
                                zip.getEntry("xl/worksheets/b.xml")),32768)) {
                            long hash=specialized ? fixtureTokens(input) : stax(input);
                            if (!specialized && i==-3) expected=hash;
                            if (expected!=hash) throw new AssertionError("Mismatched tokens");
                        }
                        if(i>=0) times[i]=System.nanoTime()-start;
                    }
                    Arrays.sort(times);
                    System.out.printf(Locale.ROOT,"specialized=%b %.2f ms%n",specialized,times[2]/1e6);
                }
            }
        } finally {Files.deleteIfExists(path);}
    }
}
