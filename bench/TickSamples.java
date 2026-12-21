import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import jdk.jfr.consumer.RecordingFile;

/** Export counts for a fixed set of methods only. Raw JFR files stay local. */
public class TickSamples {
    public static void main(String[] args) throws Exception {
        Map<String,Integer> counts = new LinkedHashMap<>();
        for (String key : new String[]{"GameTestServer.tickServer","ServerLevel.tick","LivingEntity.tick",
                "ArmorStand.tick","ArmorStand.pushEntities","LivingEntity.pushEntities",
                "EntitySection.getEntities","ClassInstanceMultiMap.iterator","NearestLivingEntitySensor.doTick",
                "SynchedEntityData.get","Brain.tick","LiveSort.apply","TickSeries$Replay.step"})
            counts.put(key,0);
        boolean roaming = args.length == 2 && args[1].equals("--roaming");
        if (roaming) {
            for (String key : new String[]{"ServerLevel.tickNonPassenger","Villager.tick","LivingEntity.aiStep",
                    "Villager.customServerAiStep","Mob.serverAiStep","PathNavigation.tick","PathFinder.findPath",
                    "Entity.move","LivingEntity.travel","Sensor.tick","LiveSort.nearby"})
                counts.put(key,0);
        }
        String healthProbe = "NearestLivingEntitySensor.doTick+LivingEntity.isAlive+SynchedEntityData.get";
        counts.put(healthProbe,0);
        int total = 0;
        try (var recording = new RecordingFile(Path.of(args[0]))) {
            while (recording.hasMoreEvents()) {
                var event=recording.readEvent();
                if (!event.getEventType().getName().equals("jdk.ExecutionSample") || event.getStackTrace()==null ||
                        !"Server thread".equals(event.getThread("sampledThread").getJavaName())) continue;
                HashSet<String> names = new HashSet<>();
                for (var frame : event.getStackTrace().getFrames()) {
                    var method=frame.getMethod();
                    String type = method.getType().getName();
                    names.add(type.substring(type.lastIndexOf('.')+1)+"."+method.getName());
                }
                if (!names.contains("GameTestServer.tickServer")) continue;
                if (names.contains("NearestLivingEntitySensor.doTick") && names.contains("LivingEntity.isAlive")
                        && names.contains("SynchedEntityData.get")) names.add(healthProbe);
                total++;
                for (String name:names) counts.computeIfPresent(name,(k,n)->n+1);
            }
        }
        if (total < 100 || (roaming
                ? counts.get("TickSeries$Replay.step")!=0 || counts.get("Brain.tick")==0
                : counts.get("TickSeries$Replay.step")==0))
            throw new AssertionError("Wrong workload in profile");
        System.out.println("method,inclusive_samples,total");
        for (var entry:counts.entrySet()) System.out.println(entry.getKey()+","+entry.getValue()+","+total);
    }
}
