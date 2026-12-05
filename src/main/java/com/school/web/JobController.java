package com.school.web;

import com.school.service.ApiException;
import com.school.service.MailJobs;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.LinkedHashMap;
import java.util.Map;

/** Status of a background email. Open to everyone: the id is a random UUID and the answer holds no private data. */
@RestController
@RequestMapping("/api/jobs")
public class JobController {
    private final MailJobs jobs;

    public JobController(MailJobs jobs) { this.jobs = jobs; }

    @GetMapping("/{id}")
    public Map<String, Object> status(@PathVariable String id) {
        MailJobs.Job j = jobs.get(id).orElseThrow(() -> ApiException.notFound("This request (it may be too old)"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", j.id());
        m.put("state", j.state().name());
        m.put("done", j.done());
        m.put("message", j.message());
        return m;
    }
}
