package dev.voxydistant.smoke;

import dev.voxydistant.DiagnosticLog;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AsyncAppender;
import org.apache.logging.log4j.core.appender.RollingFileAppender;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Integration-only rotation and retained-error check; not shipped in the mod. */
public final class DiagnosticLogCheck {
    public static void run(){
        try{
            DiagnosticLog.initialize();
            var config=((LoggerContext)LogManager.getContext(false)).getConfiguration();
            var asynchronous=(AsyncAppender)config.getAppender("VoxyDiagnosticAsync");
            var appender=(RollingFileAppender)config.getAppender("VoxyDiagnosticFile");
            for(int round=0;round<5;round++){
                DiagnosticLog.event("noxy","CHECK rotation round={}",round);
                while(asynchronous.getQueueRemainingCapacity()!=2048)Thread.sleep(10);
                Thread.sleep(50);appender.getManager().rollover();
            }
            LogManager.getLogger("dev.voxydistant.smoke").error("Diagnostic integration expected failure",new IllegalStateException("expected \"quoted\"\n错误"));
            DiagnosticLog.event("noxy","CHECK fields number={} flag={} values={}",42,true,Map.of("中文",List.of(1,2)));
            var mutable=new LinkedHashMap<String,Object>();mutable.put("before",List.of(3,4));
            DiagnosticLog.event("noxy","CHECK snapshot values={} pair={}/{} text={}",mutable,5,6,"中文\n\"quoted\"");mutable.clear();
            while(asynchronous.getQueueRemainingCapacity()!=2048)Thread.sleep(10);
            Thread.sleep(100);
            var directory=Path.of("logs/voxy-diagnostics");
            try(var files=Files.list(directory)){
                var archives=files.filter(p->p.toString().endsWith(".gz")).toList();
                if(archives.size()!=4)throw new AssertionError("Expected four retained archives: "+archives);
                for(var file:archives)try(var stream=new GZIPInputStream(Files.newInputStream(file))){if(stream.readAllBytes().length==0)throw new AssertionError("Empty archive");}
            }
            System.out.println("DISTANT_DIAGNOSTIC_ROTATION_PASS");
        }catch(java.io.IOException|InterruptedException e){throw new IllegalStateException(e);}
    }
    private DiagnosticLogCheck(){}
}
