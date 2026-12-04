package org.acme.hibcache;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import org.hibernate.annotations.NaturalId;
import org.hibernate.annotations.NaturalIdCache;

/** {@code @NaturalIdCache} without entity caching: triggers HIB-CACHE-004. */
@Entity
@NaturalIdCache
public class Sku {

    @Id
    @GeneratedValue
    private Long id;

    @NaturalId
    private String code;

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }
}
