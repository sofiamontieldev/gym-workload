
package com.epam.gym_workload.workload;

public class ReportYearRequiredException extends IllegalArgumentException {

    public ReportYearRequiredException() {
        super("Provide a year when filtering by month.");
    }
}
