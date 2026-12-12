package io.github.jeremybcook.client.metrics;

import java.util.HashMap;

public class Instances {
    private HashMap<String, Instance> instances = new HashMap<>();

    public Instances() {
        this.instances = new HashMap<>();
    }

    public Integer getCount() {
        if (this.instances == null) {
            return 0;
        }

        return this.instances.size();
    }

    public Long getRuntime(String uuid) {
        if (this.instances == null) {
            return 0L;
        }

        if (this.instances.get(uuid) == null) {
            return 0L;
        }

        return this.instances.get(uuid).getRuntime();
    }

    public Long getRuntime() {
        if (this.instances == null) {
            return 0L;
        }

        Long total = 0L;

        for (String key : this.instances.keySet()) {
            total += this.instances.get(key).getRuntime();
        }

        return total;
    }

    public void add(String uuid, Instance instance) {
        if (this.instances == null) {
            this.instances = new HashMap<>();
        }

        this.instances.put(uuid, instance);
    }

    public Instance get(String uuid) {
        if (this.instances == null) {
            return null;
        }

        return this.instances.get(uuid);
    }
}
