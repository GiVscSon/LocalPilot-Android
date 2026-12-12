package org.localpilot.android;

import android.content.Context;
import android.content.res.AssetManager;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import java.io.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A single decoder, bounded backlog and no audio on disk. */
final class DosSpeech implements AutoCloseable {
    private static final String ASSET="vosk-model-small-ru-0.22";
    private final ArrayBlockingQueue<short[]> queue=new ArrayBlockingQueue<>(50);
    private volatile boolean active=true;
    private volatile String caption="Запуск русских субтитров…", phrase="";
    private volatile int dropped;
    private final Thread decoder;

    DosSpeech(Context context) {
        Context app=context.getApplicationContext();
        decoder=new Thread(()->decode(app),"dos-ru");
        decoder.start();
    }

    void offer(short[] frame,int n) {
        if(!active) return;
        if(!queue.offer(Arrays.copyOf(frame,n))) {
            dropped+=queue.size();
            queue.clear();
        }
    }

    String caption(){return caption+(dropped==0?"":" · пропущено пакетов: "+dropped);}
    private volatile boolean words;
    boolean speaking(){return words;}
    private final ArrayDeque<DosReply.Utterance> finals=new ArrayDeque<>();
    private synchronized void finalPhrase(long id,String text){
        if(finals.size()==20)finals.removeFirst();
        finals.addLast(new DosReply.Utterance(id,text));
    }
    synchronized List<DosReply.Utterance> drainFinals(){
        List<DosReply.Utterance> copy=new ArrayList<>(finals);
        finals.clear();
        return copy;
    }
    String phrase(){return phrase;}

    private static void copy(AssetManager assets,String path,File dest) throws IOException {
        String[] children=assets.list(path);
        if(children==null) throw new IOException("Недоступны файлы модели");
        if(children.length==0){
            try(InputStream input=assets.open(path); OutputStream out=new FileOutputStream(dest)){
                byte[] buf=new byte[65536];
                int n;
                while((n=input.read(buf))!=-1) out.write(buf,0,n);
            }
        } else {
            if(!dest.isDirectory()&&!dest.mkdirs()) throw new IOException("Нет места для модели");
            for(String name:children) copy(assets,path+"/"+name,new File(dest,name));
        }
    }

    private static synchronized File install(Context app) throws IOException {
        File dir=new File(app.getNoBackupFilesDir(),ASSET);
        File marker=new File(dir,".ready");
        if(!marker.exists()){
            copy(app.getAssets(),ASSET,dir);
            if(!new File(dir,"am/final.mdl").isFile()||!marker.createNewFile())
                throw new IOException("Неполная модель");
        }
        return dir;
    }

    private void decode(Context app){
        try {
            File dir=install(app);
            if(!active) return;
            try(Model model=new Model(dir.getAbsolutePath());
                Recognizer recognizer=new Recognizer(model,48000f)){
                queue.clear();
                caption="Ожидание речи…";
                int lastDrop=dropped;
                long lastUpdate=0, utteranceId=0;
                while(active){
                    short[] frame=queue.poll(250,TimeUnit.MILLISECONDS);
                    if(frame==null) continue;
                    if(lastDrop!=dropped){ words=false; phrase=""; recognizer.reset(); lastDrop=dropped; }
                    boolean end=recognizer.acceptWaveForm(frame,frame.length);
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(!end && now-lastUpdate<250) continue;
                    lastUpdate=now;
                    String text=new JSONObject(end?recognizer.getResult():recognizer.getPartialResult())
                        .optString(end?"text":"partial","").trim();
                    words=!end&&!text.isEmpty();
                    if(end&&!text.isEmpty()){phrase=text;finalPhrase(++utteranceId,text);}
                    caption=!text.isEmpty()?text:phrase.isEmpty()?"Ожидание речи…":phrase;
                }
            }
        } catch(Exception|LinkageError e){
            if(active) caption="Распознавание недоступно · "+e.getClass().getSimpleName();
        } finally { active=false; queue.clear(); }
    }

    public void close(){active=false; decoder.interrupt(); queue.clear();}
}
