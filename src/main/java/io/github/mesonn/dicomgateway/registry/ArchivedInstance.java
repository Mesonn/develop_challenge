package io.github.mesonn.dicomgateway.registry;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One instance (image) that is safely in the DMS. The SOP Instance UID is the key: by the DICOM standard it
 * identifies exactly one image worldwide, and a changed image gets a new one.
 */
@Entity
@Table(name = "archived_instance",
        indexes = @Index(name = "idx_archived_instance_study", columnList = "study_instance_uid"))
public class ArchivedInstance {

    @Id
    @Column(name = "sop_instance_uid", length = 64)
    private String sopInstanceUid;

    @Column(name = "study_instance_uid", length = 64, nullable = false)
    private String studyInstanceUid;

    /** The DMS document that contains this instance. */
    @Column(name = "document_id", nullable = false)
    private String documentId;

    @Column(name = "archived_at", nullable = false)
    private Instant archivedAt;

    /** For JPA, which creates objects when it reads rows. */
    protected ArchivedInstance() {
    }

    public ArchivedInstance(String sopInstanceUid, String studyInstanceUid, String documentId, Instant archivedAt) {
        this.sopInstanceUid = sopInstanceUid;
        this.studyInstanceUid = studyInstanceUid;
        this.documentId = documentId;
        this.archivedAt = archivedAt;
    }

    public String sopInstanceUid() {
        return sopInstanceUid;
    }

    public String studyInstanceUid() {
        return studyInstanceUid;
    }

    public String documentId() {
        return documentId;
    }

    public Instant archivedAt() {
        return archivedAt;
    }
}
