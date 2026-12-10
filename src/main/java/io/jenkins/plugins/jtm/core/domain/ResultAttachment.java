package io.jenkins.plugins.jtm.core.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.io.Serializable;

/**
 * A file that belongs to one result (e.g. a screenshot of a failing e2e test),
 * copied into JTM by the JUnit import, {@code publishJTMResults} or a REST upload
 * ({@code $JENKINS_HOME/jtm/attachments/…}).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ResultAttachment implements Serializable {

    private static final long serialVersionUID = 1L;

    public enum Kind { IMAGE, LOG }

    /** Original file name, for display. */
    @JsonProperty("name")
    private final String name;

    /** File name inside the result's attachment folder (safe, unique). */
    @JsonProperty("file")
    private final String file;

    @JsonProperty("kind")
    private final Kind kind;

    @JsonProperty("size")
    private final long size;

    @JsonCreator
    public ResultAttachment(@JsonProperty("name") String name, @JsonProperty("file") String file,
                            @JsonProperty("kind") Kind kind, @JsonProperty("size") long size) {
        this.name = name;
        this.file = file;
        this.kind = kind;
        this.size = size;
    }

    public String getName() { return name; }
    public String getFile() { return file; }
    public Kind getKind() { return kind; }
    public long getSize() { return size; }
    public boolean isImage() { return kind == Kind.IMAGE; }
}
