package io.github.jdubois.bootui.engine.restapi.naming;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Action segments the historical verb list missed (issue #1773), next to noun routes that must stay quiet. */
@RestController
public class InvoiceActionController {

    @PostMapping("/invoices/{invoice}/mark_uncollectible")
    public String markUncollectible(@PathVariable String invoice) {
        return invoice;
    }

    @PostMapping("/invoices/{invoice}/send")
    public String send(@PathVariable String invoice) {
        return invoice;
    }

    @GetMapping("/blog/post/{id}")
    public String post(@PathVariable String id) {
        return id;
    }

    @GetMapping("/invoices/{invoice}/cancel-reasons")
    public List<String> cancelReasons(@PathVariable String invoice) {
        return List.of(invoice);
    }
}
