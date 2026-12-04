package org.acme.exposure;

import org.eclipse.microprofile.graphql.GraphQLApi;
import org.eclipse.microprofile.graphql.Query;

@GraphQLApi
public class GreetingGraphQlApi {

    @Query
    public String greeting() {
        return "hello";
    }
}
