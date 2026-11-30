package org.localpilot.android;

import android.content.Context;
import android.util.AtomicFile;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Application-private, fixed-path, bounded Microcosm checkpoint store.
 *
 * Only the packaged offline BioLab WebView can call this narrow bridge.
 * The payload stays LPBIOLAB1; this class does not create, modify or
 * activate NES weights, issue Android gestures, or run an agent.
 *
 * Each write is AtomicFile-backed. Two independent slots retain the last
 * verified state when the new active file is corrupted/interrupted.
 * Deep World.fromState validation still runs in the JS world on import.
 */
public final class BioLabNativeStore {
 private static final byte[] MAGIC="LPBIOLAB_NATIVE1\n".getBytes(StandardCharsets.US_ASCII);
 private static final int SHA_BYTES=32;
 private static final int MAX_PAYLOAD=8*1024*1024;
 private final AtomicFile current,previous;

 BioLabNativeStore(Context context){
  File directory=new File(context.getFilesDir(),"biolab-checkpoints");
  if(!directory.isDirectory()&&!directory.mkdirs()){
   throw new IllegalStateException("Cannot prepare private BioLab directory");
  }
  current=new AtomicFile(new File(directory,"current.lpbiolab"));
  previous=new AtomicFile(new File(directory,"previous.lpbiolab"));
 }

 @JavascriptInterface
 public synchronized String saveCheckpoint(String json){
  byte[] payload=validatedJson(json);
  if(payload==null)return "REJECTED";
  try{
   // Never erase the last known good checkpoint before committing the new.
   byte[] last=readValid(current);
   if(last!=null)writeAtomic(previous,last);
   writeAtomic(current,payload);
   return "OK";
  }catch(IOException|RuntimeException failure){
   // Do not expose internal paths or private world/model data to WebView.
   return "IO_ERROR";
  }
 }

 @JavascriptInterface
 public synchronized String loadCheckpoint(){
  byte[] active=readValid(current);
  if(active!=null)return new String(active,StandardCharsets.UTF_8);
  byte[] old=readValid(previous);
  if(old==null)return null;
  try{
   // Repair an interrupted/corrupt current slot from the last good state.
   writeAtomic(current,old);
  }catch(IOException ignored){
   // The validated previous slot remains readable even if repair fails.
  }
  return new String(old,StandardCharsets.UTF_8);
 }

 private static byte[] validatedJson(String json){
  if(json==null||json.length()>MAX_PAYLOAD)return null;
  byte[] bytes=json.getBytes(StandardCharsets.UTF_8);
  if(bytes.length==0||bytes.length>MAX_PAYLOAD)return null;
  try{
   JSONObject outer=new JSONObject(json);
   String seed=outer.optString("seed","");
   JSONObject settings=outer.optJSONObject("settings");
   JSONObject world=outer.optJSONObject("world");
   if(seed.trim().isEmpty()||seed.length()>64||settings==null||world==null||
      !"LPBIOLAB1".equals(world.optString("format"))||
      world.optInt("engineVersion",-1)!=1)return null;
   return bytes;
  }catch(RuntimeException|org.json.JSONException invalid){
   return null;
  }
 }

 private static byte[] checksum(byte[] bytes){
  try{return MessageDigest.getInstance("SHA-256").digest(bytes);}
  catch(NoSuchAlgorithmException unavailable){
   throw new IllegalStateException("SHA-256 missing",unavailable);
  }
 }

 private static void writeAtomic(AtomicFile target,byte[] payload)throws IOException{
  FileOutputStream file=null;
  try{
   file=target.startWrite();
   DataOutputStream out=new DataOutputStream(file);
   out.write(MAGIC);
   out.writeInt(payload.length);
   out.write(checksum(payload));
   out.write(payload);
   out.flush();
   // AtomicFile.finishWrite may log a failed sync/rename without throwing.
   // Require a successful sync and an independently validated read-back.
   file.getFD().sync();
   target.finishWrite(file);
   file=null;
   byte[] committed=readValid(target);
   if(committed==null||!MessageDigest.isEqual(payload,committed)){
    throw new IOException("Checkpoint commit verification failed");
   }
  }finally{
   if(file!=null)target.failWrite(file);
  }
 }

 private static byte[] readValid(AtomicFile target){
  try(DataInputStream in=new DataInputStream(target.openRead())){
   byte[] magic=new byte[MAGIC.length];
   in.readFully(magic);
   if(!MessageDigest.isEqual(magic,MAGIC))return null;
   int length=in.readInt();
   if(length<=0||length>MAX_PAYLOAD)return null;
   byte[] expectedSha=new byte[SHA_BYTES];
   in.readFully(expectedSha);
   byte[] payload=new byte[length];
   in.readFully(payload);
   if(in.read()!=-1||!MessageDigest.isEqual(checksum(payload),expectedSha))return null;
   if(validatedJson(new String(payload,StandardCharsets.UTF_8))==null)return null;
   return payload;
  }catch(FileNotFoundException missing){
   return null;
  }catch(IOException|RuntimeException corrupt){
   return null;
  }
 }
}
