package io.jenkins.plugins.jtm.ui.actions;

import hudson.model.Job;
import jenkins.model.Jenkins;

/**
 * Link to the Jenkins job a run or test case refers to. The stored name is the
 * job's full name ({@code folder/repo/main}); the URL comes from the job itself
 * ({@code job/folder/job/repo/job/main/}), so jobs in folders and multibranch
 * projects resolve. Names without a job ({@code manual}, deleted or not visible
 * jobs) have no link.
 */
public final class JobLinks {

    private JobLinks() {}

    /** URL of the job relative to the Jenkins root, without a leading slash, or {@code null}. */
    public static String url(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return null;
        }
        Jenkins jenkins = Jenkins.getInstanceOrNull();
        if (jenkins == null) {
            return null;
        }
        Job<?, ?> job;
        try {
            job = jenkins.getItemByFullName(jobName.trim(), Job.class);
        } catch (RuntimeException e) {
            return null;
        }
        return job == null ? null : job.getUrl();
    }
}
