package io.github.chrislee0.rowbind.mssql;

/** Output validation only. Schema checks and file decoding always run. */
public enum BulkValidation {
    /** Trust the producer. Invalid rows may fail later or be coerced by the driver. */
    NONE,
    /** Require a non-null array with exactly one entry per declared column. */
    BASIC,
    /** Also validate non-null values against declared types, sizes and precision. */
    STRICT
}
