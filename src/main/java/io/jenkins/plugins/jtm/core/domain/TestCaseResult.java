package io.jenkins.plugins.jtm.core.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Result of executing a single test case within a TestRun.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class TestCaseResult implements Serializable {

    private static final long serialVersionUID = 1L;

    @JsonProperty("testCaseId")
    private String testCaseId;

    @JsonProperty("status")
    private TestResultStatus status;

    @JsonProperty("durationMs")
    private long durationMs;

    @JsonProperty("comment")
    private String comment;

    @JsonProperty("errorMessage")
    private String errorMessage;

    @JsonProperty("stackTrace")
    private String stackTrace;

    @JsonProperty("timestamp")
    private Instant timestamp;

    @JsonProperty("executedBy")
    private String executedBy;

    /** Jenkins user id assigned to execute this case in this run (optional). */
    @JsonProperty("assignedTo")
    private String assignedTo;

    @JsonProperty("attachmentUrl")
    private String attachmentUrl;

    /** Per-step statuses for this test execution (index-aligned to test case steps). */
    @JsonProperty("stepStatuses")
    private List<TestStep.StepStatus> stepStatuses;

    /** Optional notes per step (same indices as {@link #stepStatuses}). */
    @JsonProperty("stepComments")
    private List<String> stepComments;

    /**
     * Failure analysis (triage). Deliberately separate from {@link #status} and
     * {@link #comment}: investigating a failure never changes its result, and the
     * tester's execution comment stays untouched. {@code null} = not investigated.
     */
    @JsonProperty("triageState")
    private TriageState triageState;

    /** Cause / note of the analysis (free text, e.g. root cause and ticket). */
    @JsonProperty("triageNote")
    private String triageNote;

    /** Jenkins user id of the last triage change. */
    @JsonProperty("triageBy")
    private String triageBy;

    @JsonProperty("triageAt")
    private Instant triageAt;

    /** Test output (JUnit {@code system-out}), the end of it if long. */
    @JsonProperty("systemOut")
    private String systemOut;

    /** Test error output (JUnit {@code system-err}), the end of it if long. */
    @JsonProperty("systemErr")
    private String systemErr;

    /** Files of this result (screenshots, logs), see {@link ResultAttachment}. */
    @JsonProperty("attachments")
    private List<ResultAttachment> attachments;

    public enum TestResultStatus {
        PASSED("Passed"), FAILED("Failed"), BLOCKED("Blocked"), SKIPPED("Skipped"),
        FALSE_POSITIVE("False positive"), PENDING("Pending");

        private final String label;

        TestResultStatus(String label) { this.label = label; }

        /** Readable text for views; stored values, forms and JSON keep the enum name. */
        public String getLabel() { return label; }
    }

    /**
     * Investigation progress of a failed result. There is no "resolved": a
     * failure is never fixed in its own run – the next run shows that.
     */
    public enum TriageState {
        NOT_INVESTIGATED, INVESTIGATED;

        /**
         * Case-insensitive; the former state RESOLVED (stored data, older
         * clients) reads as INVESTIGATED.
         *
         * @throws IllegalArgumentException for any other value
         */
        @JsonCreator
        public static TriageState parse(String value) {
            String v = value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT);
            if ("RESOLVED".equals(v)) {
                return INVESTIGATED;
            }
            return valueOf(v);
        }
    }

    public TestCaseResult() {
        this.timestamp = Instant.now();
        this.stepStatuses = new ArrayList<>();
        this.stepComments = new ArrayList<>();
    }

    public TestCaseResult(String testCaseId, TestResultStatus status, long durationMs) {
        this();
        this.testCaseId = Objects.requireNonNull(testCaseId);
        this.status = Objects.requireNonNull(status);
        this.durationMs = durationMs;
    }

    public String getDurationFormatted() {
        if (durationMs < 1000) return durationMs + "ms";
        if (durationMs < 60000) return String.format(Locale.ROOT, "%.2fs", durationMs / 1000.0);
        return String.format(Locale.ROOT, "%dm %.1fs", durationMs / 60000, (durationMs % 60000) / 1000.0);
    }

    // Getters / Setters
    public String getTestCaseId() { return testCaseId; }
    public void setTestCaseId(String testCaseId) { this.testCaseId = testCaseId; }
    public TestResultStatus getStatus() { return status; }
    public void setStatus(TestResultStatus status) { this.status = status; }
    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public String getStackTrace() { return stackTrace; }
    public void setStackTrace(String stackTrace) { this.stackTrace = stackTrace; }
    public Instant getTimestamp() { return timestamp; }
    public void setTimestamp(Instant timestamp) { this.timestamp = timestamp; }
    public String getExecutedBy() { return executedBy; }
    public void setExecutedBy(String executedBy) { this.executedBy = executedBy; }
    public String getAssignedTo() { return assignedTo; }
    public void setAssignedTo(String assignedTo) { this.assignedTo = assignedTo; }
    public String getAttachmentUrl() { return attachmentUrl; }
    public void setAttachmentUrl(String attachmentUrl) { this.attachmentUrl = attachmentUrl; }
    /**
     * Ignored for Jackson so only {@link #stepStatuses} + {@link #setStepStatuses} define the property;
     * a visible getter would duplicate the field and can yield wrong JSON vs. the backing field.
     */
    @JsonIgnore
    public List<TestStep.StepStatus> getStepStatuses() {
        return stepStatuses == null ? Collections.emptyList() : Collections.unmodifiableList(stepStatuses);
    }
    public void setStepStatuses(List<TestStep.StepStatus> stepStatuses) {
        this.stepStatuses = stepStatuses == null ? new ArrayList<>() : new ArrayList<>(stepStatuses);
    }

    @JsonIgnore
    public List<String> getStepComments() {
        return stepComments == null ? Collections.emptyList() : Collections.unmodifiableList(stepComments);
    }

    public void setStepComments(List<String> stepComments) {
        this.stepComments = stepComments == null ? new ArrayList<>() : new ArrayList<>(stepComments);
    }

    public TriageState getTriageState() { return triageState; }
    public void setTriageState(TriageState triageState) { this.triageState = triageState; }
    public String getTriageNote() { return triageNote; }
    public void setTriageNote(String triageNote) { this.triageNote = triageNote; }
    public String getTriageBy() { return triageBy; }
    public void setTriageBy(String triageBy) { this.triageBy = triageBy; }
    public Instant getTriageAt() { return triageAt; }
    public void setTriageAt(Instant triageAt) { this.triageAt = triageAt; }
    public String getSystemOut() { return systemOut; }
    public void setSystemOut(String systemOut) { this.systemOut = systemOut; }
    public String getSystemErr() { return systemErr; }
    public void setSystemErr(String systemErr) { this.systemErr = systemErr; }

    public List<ResultAttachment> getAttachments() {
        return attachments == null ? List.of() : java.util.Collections.unmodifiableList(attachments);
    }

    public void setAttachments(List<ResultAttachment> attachments) {
        this.attachments = attachments == null || attachments.isEmpty() ? null : new ArrayList<>(attachments);
    }

    /** Stack trace, output or attachments to show beyond the error message. */
    @JsonIgnore
    public boolean hasDetails() {
        return (stackTrace != null && !stackTrace.isBlank()) || (systemOut != null && !systemOut.isBlank())
            || (systemErr != null && !systemErr.isBlank()) || (attachments != null && !attachments.isEmpty());
    }

    @JsonIgnore
    public List<ResultAttachment> getImageAttachments() {
        return getAttachments().stream().filter(ResultAttachment::isImage).collect(java.util.stream.Collectors.toList());
    }

    @JsonIgnore
    public List<ResultAttachment> getLogAttachments() {
        return getAttachments().stream().filter(a -> !a.isImage()).collect(java.util.stream.Collectors.toList());
    }

    /** Never {@code null} (for views): missing state means not investigated. */
    @JsonIgnore
    public TriageState getTriageStateOrDefault() {
        return triageState == null ? TriageState.NOT_INVESTIGATED : triageState;
    }

    /** Jelly-safe note ({@code ""} instead of {@code null}). */
    @JsonIgnore
    public String getTriageNoteValue() {
        return triageNote == null ? "" : triageNote;
    }

    /** FAILED or BLOCKED: results that need an analysis. */
    @JsonIgnore
    public boolean isFailure() {
        return status == TestResultStatus.FAILED || status == TestResultStatus.BLOCKED;
    }

    /** Whether any triage information is present. */
    @JsonIgnore
    public boolean hasTriage() {
        return (triageState != null && triageState != TriageState.NOT_INVESTIGATED)
            || (triageNote != null && !triageNote.isBlank());
    }

    /** Copies state, note, author and time from {@code other}. */
    public void copyTriageFrom(TestCaseResult other) {
        this.triageState = other.triageState;
        this.triageNote = other.triageNote;
        this.triageBy = other.triageBy;
        this.triageAt = other.triageAt;
    }

    /**
     * Copies the execution details recorded by an import or pipeline (duration,
     * error message, stack trace, output, attachments) from {@code other}, so a
     * manual status change does not discard them.
     */
    public void copyExecutionDetailsFrom(TestCaseResult other) {
        this.durationMs = other.durationMs;
        this.errorMessage = other.errorMessage;
        this.stackTrace = other.stackTrace;
        this.systemOut = other.systemOut;
        this.systemErr = other.systemErr;
        this.attachmentUrl = other.attachmentUrl;
        setAttachments(other.attachments);
    }
}
