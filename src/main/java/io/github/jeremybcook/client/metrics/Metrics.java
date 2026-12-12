package io.github.jeremybcook.client.metrics;

import java.util.HashMap;

public class Metrics {
    private HashMap<String, Instances> urls  = new HashMap<>();
    private HashMap<String, Instance>  uuids = new HashMap<>();

    public Long getRuntime(String uuid) {
        if (this.uuids == null) {
            return 0L;
        }

        if (this.uuids.get(uuid) == null) {
            return 0L;
        }

        return this.uuids.get(uuid).getRuntime();
    }

    public Long getRuntime() {
        if (this.uuids == null) {
            return 0L;
        }

        Long total = 0L;

        for (String key : this.uuids.keySet()) {
            total += this.uuids.get(key).getRuntime();
        }

        return total;
    }

    public String callStart(String url) {
        Instance instance = new Instance(url);
        String   uuid     = instance.getUUID();

        // check if urls is null
        if (!this.urls.containsKey(url)) {
            this.urls.put(url, new Instances());
        }

        // add new instance to urls
        this.urls.get(url).add(uuid, instance);

        // add new instance to uuids
        this.uuids.put(uuid, instance);

        return uuid;
    }

    public Long callEnd(String uuid) {
        if (this.uuids == null) {
            return 0L;
        }

        if (this.uuids.get(uuid) == null) {
            return 0L;
        }

        this.uuids.get(uuid).end();

        return this.uuids.get(uuid).getRuntime();
    }
}
