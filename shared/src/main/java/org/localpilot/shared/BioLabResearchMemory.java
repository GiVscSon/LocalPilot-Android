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
  return appendChecked(appFilesDir,policySha,NO_ADAPTERS,immutable,BioLabLpbt2Store.FLAG_NATIVE_BACKEND,cancelled);
 }
 public static Receipt appendFrozen(File appFilesDir,byte[] basePolicy,BioLabFrozenPpo.Verified verified,BooleanSupplier cancelled)throws IOException{
  if(basePolicy==null||basePolicy.length!=35120||verified==null||cancelled==null)throw new IllegalArgumentException("Invalid frozen journal request");
  if(!StudentPolicyNet.fromBytes(basePolicy).sha256().equals(verified.policySha()))throw new IOException("Frozen policy mismatch");
  synchronized(LOCK){
   if(cancelled.getAsBoolean())throw new java.util.concurrent.CancellationException("Research STOP");
   // Save the exact scoped snapshot alongside the journal, never active weights.
   var dir=appFilesDir.toPath().resolve("biolab-lpbt2/snapshots");java.nio.file.Files.createDirectories(dir);
   if(java.nio.file.Files.isSymbolicLink(dir)||java.nio.file.Files.isSymbolicLink(dir.getParent()))throw new IOException("Unsafe snapshot path");
   saveEvidence(dir,verified.snapshotSha(),verified.snapshotBytes());
   saveEvidence(dir,BioLabLpbt2Store.sha256(basePolicy),basePolicy);
   return appendChecked(appFilesDir,BioLabLpbt2Store.sha256(basePolicy),verified.snapshotSha(),verified.records(),
    BioLabLpbt2Store.FLAG_NATIVE_BACKEND|BioLabLpbt2Store.FLAG_ADAPTERS_FROZEN,cancelled);
  }
 }
 private static void saveEvidence(java.nio.file.Path dir,byte[] digest,byte[] bytes)throws IOException{
  StringBuilder name=new StringBuilder();for(byte b:digest)name.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
  var target=dir.resolve(name+".bin");
  if(java.nio.file.Files.exists(target)){
   if(java.nio.file.Files.isSymbolicLink(target)||java.nio.file.Files.size(target)!=bytes.length||
      !java.util.Arrays.equals(java.nio.file.Files.readAllBytes(target),bytes))throw new IOException("Evidence checksum mismatch");
   return;
  }
  long used=0;try(var stream=java.nio.file.Files.newDirectoryStream(dir)){for(var p:stream){
   if(!java.nio.file.Files.isRegularFile(p)||java.nio.file.Files.isSymbolicLink(p))throw new IOException("Unsafe evidence directory");
   used+=java.nio.file.Files.size(p);if(used>4L*1024*1024)throw new IOException("Snapshot quota");
  }}
  if(used+bytes.length>4L*1024*1024)throw new IOException("Snapshot quota");
  var temp=java.nio.file.Files.createTempFile(dir,"evidence-",".pending");
  try{
   try(var output=new java.io.FileOutputStream(temp.toFile())){output.write(bytes);output.getFD().sync();}
   java.nio.file.Files.move(temp,target,java.nio.file.StandardCopyOption.ATOMIC_MOVE);
  }finally{java.nio.file.Files.deleteIfExists(temp);}
 }
 private static Receipt appendChecked(File appFilesDir,byte[] policySha,byte[] adapterSha,List<BioLabLpbt2Store.Record> immutable,int flags,BooleanSupplier cancelled)throws IOException{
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
     flags,policySha,adapterSha,immutable),cancelled);
   return new Receipt(session,n,total+n);
  }
 }
}
