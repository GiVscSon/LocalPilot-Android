package org.localpilot.shared;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Diagnostic-only memory of verified fixed-policy research rollouts.
 * No consumer may use these frames as a PPO admission certificate.
 * One process-wide monitor serializes access to the app-private journal.
 */
public final class BioLabResearchMemory {
 private static final Object LOCK=new Object();
 private static final byte[] NO_ADAPTERS=BioLabLpbt2Store.sha256(
     "BIOLAB_FIXED_OFFSET_BRAIN_OFF_DIAGNOSTIC_V1".getBytes(StandardCharsets.US_ASCII));
 private BioLabResearchMemory(){}
 public record Receipt(int sessionId,int written,long totalRecords){}
 public static Receipt append(File appFilesDir,byte[] basePolicy,List<BioLabLpbt2Store.Record> records,
     BooleanSupplier cancelled)throws IOException{
  if(basePolicy==null||basePolicy.length!=35120||records==null||records.isEmpty()||records.size()>256)
   throw new IllegalArgumentException("Invalid fixed research batch");
  if(cancelled==null)throw new IllegalArgumentException("Cancellation required");
  byte[] policySha=BioLabLpbt2Store.sha256(basePolicy);
  List<BioLabLpbt2Store.Record> immutable=List.copyOf(records);
  for(var r:immutable){
   if(r.frozenSnapshot||r.adapterModeCode!=0||!r.nativeBackend||r.lineageId<=0)
    throw new IllegalArgumentException("Diagnostic native fixed-policy records only");
   for(float d:r.adapterDelta6())if(d!=0f)throw new IllegalArgumentException("Unexpected adapter delta");
  }
  synchronized(LOCK){
   if(cancelled.getAsBoolean())throw new java.util.concurrent.CancellationException("Research STOP");
   BioLabLpbt2Store store=new BioLabLpbt2Store(appFilesDir);
   // Do not truncate an ambiguous/corrupt journal in this first integration.
   // Read strictly; recovery of a torn tail remains an explicit maintenance operation.
   if(store.logFile().length()>store.maxFileBytes())throw new IOException("LPBT2 cap");
   List<BioLabLpbt2Store.Chunk> chunks=store.readAllChunks();
   long total=0;int maxSession=0;
   for(var c:chunks){total+=c.records().size();maxSession=Math.max(maxSession,c.sessionId);}
   if(maxSession==Integer.MAX_VALUE)throw new IOException("Session counter exhausted");
   int session=maxSession+1;
   int n=store.appendChunk(BioLabLpbt2Store.DOMAIN_ID,new BioLabLpbt2Store.Chunk(session,
     BioLabLpbt2Store.FLAG_NATIVE_BACKEND,policySha,NO_ADAPTERS,immutable),cancelled);
   return new Receipt(session,n,total+n);
  }
 }
}
