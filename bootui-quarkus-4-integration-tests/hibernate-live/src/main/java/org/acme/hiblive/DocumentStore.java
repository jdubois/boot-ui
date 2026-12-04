package org.acme.hiblive;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

/** Each call is its own transaction and persistence context, so {@link #find} reads the row back from the database. */
@ApplicationScoped
public class DocumentStore {

    @Inject
    EntityManager entityManager;

    @Transactional
    public long save(String title, String body, byte[] payload, String notes) {
        Document document = new Document();
        document.setTitle(title);
        document.setBody(body);
        document.setPayload(payload);
        document.setNotes(notes);
        entityManager.persist(document);
        entityManager.flush();
        return document.getId();
    }

    @Transactional
    public Document find(long id) {
        return entityManager.find(Document.class, id);
    }
}
