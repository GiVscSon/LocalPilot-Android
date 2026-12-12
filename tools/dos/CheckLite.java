package org.localpilot.android;
import com.sun.net.httpserver.*;
import java.net.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
public class CheckLite{
 public static void main(String[] args)throws Exception{
  HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  byte[] a=new byte[345678];new Random(123).nextBytes(a);
  String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(a));
  File dir=Files.createTempDirectory("lite").toFile();
  server.createContext("/",h->{
   String mode=h.getRequestURI().getPath();
   int start=mode.equals("/full")?0:12345;
   if(start!=0)h.getResponseHeaders().set("Content-Range","bytes "+(mode.equals("/bad")?1:start)+"-345677/345678");
   h.sendResponseHeaders(start==0?200:206,a.length-start);
   h.getResponseBody().write(a,start,a.length-start);h.close();
  });
  server.start();
  try {
   for(String mode:new String[]{"resume","full","bad","hash"}){
    File dest=new File(dir,mode);
    Files.write(Path.of(dest+".part"),Arrays.copyOf(a,12345));
    boolean ok=mode.equals("resume")||mode.equals("full");
    try{
     DosDownload.get(dest,"http://127.0.0.1:"+server.getAddress().getPort()+"/"+mode,mode.equals("hash")?"bad":hash,a.length);
     assert ok&&DosDownload.valid(dest,hash);
    }catch(IOException e){assert !ok&&!dest.exists();}
    System.out.println(mode+" OK");
   }
   File zip=new File(dir,"v.zip");
   try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(zip))){
    out.putNextEntry(new ZipEntry("v/../outside"));out.write(1);
   }
   try{DosDownload.unpack(zip,new File(dir,"v"));throw new AssertionError();}catch(IOException good){assert !new File(dir,"outside").exists();}
   System.out.println("archive traversal rejected");
   for(int pace:new int[]{8,18,30}){
    DosReply policy=new DosReply(); policy.pace(pace);
    policy.observe(new DosReply.Utterance(1,"мы выиграли бой"),1);
    policy.complete(policy.begin(2,true),"",3);
    policy.delivered(policy.poll(4,false,true),true,5);
    int at=pace*1000+5;
    policy.observe(new DosReply.Utterance(2,"вот следующая атака"),at-5);
    assert policy.begin(at-1,true)==null&&policy.begin(at,true)!=null;
    System.out.println("pace "+pace+" OK");
   }
  }finally{server.stop(0);}
 }
}
