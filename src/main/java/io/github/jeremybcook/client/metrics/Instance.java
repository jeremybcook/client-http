package io.github.jeremybcook.client.metrics;

import java.util.HashMap;
import java.util.UUID;

public class Instance {
    private String                  url;
    private HashMap<String, String> params;
    private Long                    startTime;
    private Long                    endTime;
    private String                  uuid;
    
    public Instance () {
        this.url       = null;
        this.params    = new HashMap<String, String>();
        this.startTime = null;
        this.endTime   = null;
        this.uuid      = UUID.randomUUID().toString();

        begin();
    }

    public Instance (String url) {
        this.url       = url;
        this.params    = new HashMap<String, String>();
        this.startTime = null;
        this.endTime   = null;
        this.uuid      = UUID.randomUUID().toString();

        begin();
    }

    public void begin() { this.startTime = System.nanoTime(); }
    public Long end()   { this.startTime = System.nanoTime(); return this.endTime - this.startTime; }

    public String                  getUrl()       { return url;                 }
    public Long                    getStartTime() { return startTime;           }
    public Long                    getEndTime()   { return endTime;             }
    public String                  getUUID()      { return uuid;                }
    public Long                    getRuntime()   { return endTime - startTime; }
    public HashMap<String, String> getParams()    { return params;              }

    public void setUrl      (String                  url      ) { this.url       = url;       }
    public void setStartTime(Long                    startTime) { this.startTime = startTime; }
    public void setEndTime  (Long                    endTime  ) { this.endTime   = endTime;   }
    public void setUUID     (String                  uuid     ) { this.uuid      = uuid;      }
    public void setParams   (HashMap<String, String> params   ) { this.params    = params;    }
}