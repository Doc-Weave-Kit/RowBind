package io.github.chrislee0.rowbind;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;

/** Allocation probes on a generated ASCII worksheet. The byte counter is not a general XML parser. */
public final class XmlProfile {
    static final com.sun.management.ThreadMXBean MX =
        (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    static final int N=3000;
    private static long count(InputStream input, int mode) throws Exception {
        long cells=0, chars=0;
        if (mode==0) {
            int a=0,b=0;
            byte[] bytes=new byte[8192];
            int n;
            while ((n=input.read(bytes))>=0) for (int i=0;i<n;i++) {
                int c=bytes[i];
                if (a=='<' && b=='c' && (c=='>' || c==' ')) cells++;
                a=b; b=c;
            }
        } else {
            XMLStreamReader xml=Xml.factory().createXMLStreamReader(input);
            try {
                while (xml.hasNext()) {
                    int event=xml.next();
                    if (event==XMLStreamConstants.START_ELEMENT) {
                        if ("c".equals(xml.getLocalName())) {
                            cells++;
                            if (mode>=2) {
                                String type=xml.getAttributeValue(null,"t");
                                chars+=type==null ? 0 : type.length();
                            }
                        }
                    } else if (event==XMLStreamConstants.CHARACTERS && mode==3) {
                        chars+=xml.getText().length();
                    }
                }
            } finally { xml.close(); }
        }
        if (cells!=(N+1)*82 || (mode>=2 && chars<=0)) throw new AssertionError(cells);
        return chars;
    }
    public static void main(String[] args) throws Exception {
        Path path=Files.createTempFile("stax",".xlsx");
        try {
            Fixtures.workbook(path,N,false,"",80);
            try (ZipFile zip=new ZipFile(path.toFile())) {
                for (int mode=0;mode<=3;mode++) for(int size:new int[]{8192,32768,65536}) {
                    if (mode!=2 && size!=32768) continue;
                    long[] ns=new long[5],alloc=new long[5];
                    long tid=Thread.currentThread().getId();
                    for(int i=-2;i<5;i++) {
                        long initial=MX.getThreadAllocatedBytes(tid),start=System.nanoTime();
                        try(InputStream in=new BufferedInputStream(zip.getInputStream(
                                zip.getEntry("xl/worksheets/b.xml")),size)) {
                            count(in,mode);
                        }
                        if(i>=0) { ns[i]=System.nanoTime()-start; alloc[i]=MX.getThreadAllocatedBytes(tid)-initial; }
                    }
                    Arrays.sort(ns); Arrays.sort(alloc);
                    System.out.printf(Locale.ROOT,"mode %d buffer %d %.1f ms %.1f B/row%n",mode,size,ns[2]/1e6,alloc[2]/(double)N);
                }
            }
        } finally { Files.delete(path); }
    }
}
