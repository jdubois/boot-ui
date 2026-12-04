package org.acme.hibkotlin

import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.Id

/** The negative control for HIB-ENTITY-011: a regular Kotlin class, which the rule must not report. */
@Entity
class Author(var name: String) {

    @Id
    @GeneratedValue
    var id: Long? = null
}
