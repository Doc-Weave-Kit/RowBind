package io.github.chrislee0.rowbind;

import io.github.chrislee0.rowbind.internal.storage.StringStore;
import java.nio.file.*;
import java.util.*;

public final class StorageChecks {
    public static void main(String[] args) throws Exception {
        for (int width : new int[]{8,12}) {
            try (StringStore store = new StringStore(() -> {},1L<<30,width==8?1000:Integer.MAX_VALUE)) {
                for (int i=0;i<20000;i++) store.add("字"+i);
                for (int i=19999;i>=0;i-=31) {
                    String value = "字"+i;
                    if (store.length(i)!=value.length() || !store.get(i).equals(value)) throw new AssertionError();
                }
                if (store.logicalBytes()!=width*20000L+148890) throw new AssertionError(store.logicalBytes());
            }
        }
        Path csv = Files.createTempFile("sparse",".csv");
        try {
            String[] names = new String[300], row = new String[300];
            ProjectedColumn[] columns = new ProjectedColumn[300];
            for (int i=0;i<300;i++) {
                names[i] = "c"+i;
                columns[299-i] = new ProjectedColumn(names[i],Integer.class);
            }
            Arrays.fill(row,"");
            row[0]="1"; row[299]="2";
            String first = String.join(",",row);
            row[0]=""; row[299]=""; row[119]="3";
            Files.write(csv,Arrays.asList(String.join(",",names),first,String.join(",",row)));
            try (RowCursor<Object[]> cursor = RowBind.raw(csv).reusingCursor(columns)) {
                Object[] a = cursor.next();
                if (!a[299].equals(1) || !a[0].equals(2)) throw new AssertionError();
                Object[] b = cursor.next();
                if (b[0]!=null || b[299]!=null || !b[180].equals(3)) throw new AssertionError();
            }
        } finally { Files.delete(csv); }
        System.out.println("Storage checks passed");
    }
}
