package org.localpilot.android;

import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** One private world slot. No paths from JavaScript, no NES model access. */
final class BioLabWorldStore {
 static final int MAX_BYTES=8*1024*1024;
 private static final int MAGIC=0x4c504257;
 private final AtomicFile file;
 BioLabWorldStore(File filesDir){
  file=new AtomicFile(new File(filesDir,"biolab-world-v1.bin"));
 }
 private static byte[] digest(byte[] data){
  try{return MessageDigest.getInstance("SHA-256").digest(data);}
  catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
 }
 void save(String json)throws IOException{
  if(json==null||json.length()>MAX_BYTES)throw new IOException("checkpoint size");
  byte[] bytes=json.getBytes(StandardCharsets.UTF_8);
  if(bytes.length==0||bytes.length>MAX_BYTES)throw new IOException("checkpoint size");
  FileOutputStream stream=file.startWrite();
  try{
   DataOutputStream out=new DataOutputStream(stream);
   out.writeInt(MAGIC);out.writeInt(bytes.length);out.write(digest(bytes));out.write(bytes);out.flush();
   file.finishWrite(stream);
  }catch(IOException|RuntimeException failure){file.failWrite(stream);throw failure;}
 }
 String load()throws IOException{
  if(!file.getBaseFile().exists()&&!new File(file.getBaseFile().getPath()+".bak").exists())return null;
  try(DataInputStream in=new DataInputStream(file.openRead())){
   if(in.readInt()!=MAGIC)throw new IOException("checkpoint format");
   int length=in.readInt();
   if(length<=0||length>MAX_BYTES)throw new IOException("checkpoint size");
   byte[] expected=new byte[32],bytes=new byte[length];
   in.readFully(expected);in.readFully(bytes);
   if(in.read()!=-1||!MessageDigest.isEqual(expected,digest(bytes)))throw new IOException("checkpoint checksum");
   return new String(bytes,StandardCharsets.UTF_8);
  }
 }
}
