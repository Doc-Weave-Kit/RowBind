package io.github.chrislee0.rowbind;

import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;

public final class NativeChecks {
    public static void main(String[] args) throws Exception {
        double midpoint=1d+Math.scalb(1d,-24);
        double[] values={0.0,-0.0,0.01,0.1,-0.25,9999999.99,1.23456789,1e-8,midpoint,
                Math.nextUp(midpoint),Math.nextDown(midpoint),Double.MIN_VALUE,Double.MAX_VALUE,1e7};
        Path file=Files.createTempFile("numeric",".xlsb");
        try {
            BinaryFixtures.workbook(file,values.length,false,0,values);
            for (Class<?> type : new Class<?>[]{Float.class,BigDecimal.class}) {
                try (RowCursor<Object[]> rows=RowBind.raw(file).reusingCursor(new ProjectedColumn("ID",type))) {
                    for(double value : values) {
                        String text=Xlsb.numberText(value);
                        Object expected=type==Float.class ? Float.valueOf(Double.toString(value)) : new BigDecimal(text);
                        Object actual=rows.next()[0];
                        if (!expected.equals(actual)) throw new AssertionError(expected+" != "+actual);
                    }
                }
            }
        } finally { Files.delete(file); }

        RowBuffer buffer=new RowBuffer(2,false);
        byte day=RowBuffer.target(LocalDate.class);
        for(boolean epoch:new boolean[]{true,false}) for(double d:new double[]{-1,0,59,61,61.9999999999}) {
            buffer.set(1,RowBuffer.SERIAL,Double.doubleToRawLongBits(d));
            if (!buffer.nativeValue(1,day,epoch,ZoneId.systemDefault()).equals(io.github.chrislee0.rowbind.internal.binding.Values
                    .excelDate(d,epoch).toLocalDate())) throw new AssertionError();
        }
        for(String run:Arrays.asList("_x005F_x0041_","_x000D__x000A_","_xinvalid_","x_y_xABCD_","_xD83D__xDE00_")) {
            StringBuilder b=new StringBuilder("pre_").append(run);
            Xml.decodeRun(b,4);
            if (!b.toString().equals("pre_"+Xml.unescape(run))) throw new AssertionError(run);
        }
        System.out.println("Native conversion checks passed");
    }
}
