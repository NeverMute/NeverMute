package org.nevermute.android;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Labels observed seeders without presenting a trackerless swarm estimate as a global count. */
final class SwarmStatusFormatter {
    static final long MAX_SAMPLE_AGE_MS=15000;
    static final String UNKNOWN="Known seeders: — (not measured)";

    static final class Presentation {
        final boolean available;
        final String summary,detail;
        Presentation(boolean available,String summary,String detail){this.available=available;this.summary=summary;this.detail=detail;}
        String text(){return summary+"\n"+detail+"\nObserved lower bound; network total unknown.";}
    }

    static Presentation format(JsonObject snapshot,long now){
        try{
            if(snapshot==null||!requiredBoolean(snapshot,"status_available"))return unavailable(snapshot);
            long sampled=requiredCount(snapshot,"sampled_at"),remote=requiredCount(snapshot,"connected_seeds");
            boolean local=requiredBoolean(snapshot,"local_seeding");
            if(sampled==0||sampled>now+1000||now-sampled>MAX_SAMPLE_AGE_MS||remote==Long.MAX_VALUE)return unavailable(null);
            return new Presentation(true,"Known seeders: "+(remote+(local?1:0))+"+",remote+" connected · "+(local?"You are seeding":"You are not seeding"));
        }catch(RuntimeException invalid){return unavailable(null);}
    }

    private static Presentation unavailable(JsonObject snapshot){
        String reason=snapshot!=null&&snapshot.has("reason")?snapshot.get("reason").getAsString():"";
        return new Presentation(false,UNKNOWN,"paused".equals(reason)?"Transfers are paused.":"No active torrent measurement.");
    }
    private static long requiredCount(JsonObject value,String name){JsonElement field=value.get(name);if(field==null||!field.isJsonPrimitive()||!field.getAsJsonPrimitive().isNumber()||!field.getAsString().matches("[0-9]+"))throw new IllegalArgumentException("Missing observed count");return Long.parseLong(field.getAsString());}
    private static boolean requiredBoolean(JsonObject value,String name){JsonElement field=value.get(name);if(field==null||!field.isJsonPrimitive()||!field.getAsJsonPrimitive().isBoolean())throw new IllegalArgumentException("Missing observation flag");return field.getAsBoolean();}
}
