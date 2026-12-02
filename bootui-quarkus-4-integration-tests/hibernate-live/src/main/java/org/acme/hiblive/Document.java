package org.acme.hiblive;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One model for every database: on PostgreSQL, {@code body} and {@code payload} bind as {@code oid} large objects
 * (HIB-MAP-024), while {@code notes} is the documented {@code text} remedy and must never be reported.
 */
@Entity
public class Document {

    @Id
    @GeneratedValue
    private Long id;

    private String title;

    @Lob
    private String body;

    @Lob
    private byte[] payload;

    @Lob
    @JdbcTypeCode(SqlTypes.LONG32VARCHAR)
    private String notes;

    public Long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public byte[] getPayload() {
        return payload;
    }

    public void setPayload(byte[] payload) {
        this.payload = payload;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }
}
