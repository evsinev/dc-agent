package com.payneteasy.dcagent.operator.service.rollout.plan;

import com.payneteasy.dcagent.operator.service.checktext.CheckReport;

/** The result of a check of one app: a report or an error. */
public record AppCheck(CheckReport report, String error) {

    public static AppCheck of(CheckReport aReport) {
        return new AppCheck(aReport, null);
    }

    public static AppCheck failed(String aError) {
        return new AppCheck(null, aError);
    }
}
