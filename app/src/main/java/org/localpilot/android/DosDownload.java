package org.localpilot.android;

import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.zip.*;

final class DosDownload {
    static final String Q="Qwen3.5-0.8B-Q4_0.gguf", V="vosk-model-small-ru-0.22";
    static final String QSHA="57d1997790d1744fba5b40a7317df71ea5e2acee28c47e78f0cce39c0703f8cf";
    static final String VSHA="961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4";
    static volatile boolean busy, paused;
    static volatile String status="";
    static boolean ready(File root){
        return new File(root,"embedded-model/"+Q).length()==563036064L &&
          new File(root,V+"/.ready").isFile() && new File(root,V+"/am/final.mdl").isFile();
    }
    static synchronized void start(File root){
        if(busy)return;
        busy=true;
        paused=false;
        new Thread(()->{
            try{
                File dir=new File(root,"embedded-model");
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Нет места");
                get(new File(dir,Q),"https://huggingface.co/ggml-org/Qwen3.5-0.8B-GGUF/resolve/807dfd9a6fadbf703207aac3bfb0b2b3040d077c/"+Q+"?download=true",QSHA,563036064L);
                File target=new File(root,V);
                if(!ready(root)){
                    File zip=new File(root,V+".zip");
                    get(zip,"https://alphacephei.com/vosk/models/"+V+".zip",VSHA,65000000L);
                    status="Распаковка Vosk";
                    unpack(zip,target);
                    zip.delete();
                }
                status="Qwen и Vosk готовы";
            }catch(Exception e){status=paused?"Пауза · можно продолжить":"Загрузка · "+e.getClass().getSimpleName()+" · "+String.valueOf(e.getMessage()).split("https?://")[0];}
            finally{busy=false;}
        },"dos-models").start();
    }
    static boolean valid(File file,String hash)throws Exception{
        if(!file.isFile())return false;
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] buffer=new byte[131072];
        try(InputStream in=new FileInputStream(file)){
            for(int n;(n=in.read(buffer))!=-1;)digest.update(buffer,0,n);
        }
        StringBuilder hex=new StringBuilder();
        for(byte b:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        return hash.equals(hex.toString());
    }
    static void get(File file,String address,String hash,long max)throws Exception{
        status="Проверка "+file.getName();
        if(valid(file,hash))return;
        File part=new File(file+".part");
        if(part.length()>max&&!part.delete())throw new IOException("Ошибка файла");
        long offset=part.length();
        if(offset>0&&valid(part,hash)){
            if(!part.renameTo(file))throw new IOException("Ошибка установки");
            return;
        }
        if(offset==max){if(!part.delete())throw new IOException("Ошибка очистки");offset=0;}
        HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();
        try{
            c.setConnectTimeout(20000);c.setReadTimeout(30000);
            c.setRequestProperty("Accept-Encoding","identity");
            if(offset>0)c.setRequestProperty("Range","bytes="+offset+"-");
            int code=c.getResponseCode();
            if(code==416){part.delete();throw new IOException("Нажмите продолжить для перезапуска");}
            boolean append=code==206;
            if(append&&!String.valueOf(c.getHeaderField("Content-Range")).startsWith("bytes "+offset+"-"))
                throw new IOException("Неверное смещение");
            if(!append&&code!=200)throw new IOException("HTTP "+code);
            long bytes=append?offset:0;
            long length=c.getContentLengthLong();
            long total=length>0?bytes+length:max;
            if(total>max)throw new IOException("Размер превышен");
            try(InputStream in=c.getInputStream();OutputStream out=new FileOutputStream(part,append)){
                byte[] buf=new byte[131072];
                for(int n;(n=in.read(buf))!=-1;){
                    if(paused)throw new InterruptedIOException();
                    bytes+=n;
                    if(bytes>max)throw new IOException("Размер превышен");
                    out.write(buf,0,n);
                    status=(hash.equals(QSHA)?"Qwen":"Vosk")+" · "+bytes/1000000+" МБ · "+(100*bytes/total)+"%";
                }
            }
            if(length>0&&bytes<total)throw new EOFException("Продолжите загрузку");
        }finally{c.disconnect();}
        if(!valid(part,hash)){part.delete();throw new IOException("Не совпал SHA-256");}
        if(!part.renameTo(file))throw new IOException("Ошибка установки");
    }
    static void unpack(File zip,File target)throws IOException{
        String prefix=target.getCanonicalPath()+File.separator;
        try(ZipInputStream in=new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))){
            byte[] buf=new byte[65536];
            long sum=0;
            for(ZipEntry entry;(entry=in.getNextEntry())!=null;){
                if(entry.isDirectory())continue;
                File file=new File(target.getParentFile(),entry.getName());
                if(!file.getCanonicalPath().startsWith(prefix))throw new IOException("Неверный путь");
                File dir=file.getParentFile();
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Нет места");
                try(OutputStream out=new FileOutputStream(file)){
                    for(int n;(n=in.read(buf))!=-1;){
                        if((sum+=n)>200000000L)throw new IOException("Размер превышен");
                        out.write(buf,0,n);
                    }
                }
            }
        }
        if(!new File(target,"am/final.mdl").isFile()||!new File(target,"graph/HCLr.fst").isFile())throw new IOException("Архив неполный");
        new File(target,".ready").createNewFile();
    }
}
