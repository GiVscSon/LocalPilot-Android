package org.localpilot.android;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Locale;

final class DosReply {
    static final long TTL_MS=12000, COOLDOWN_MS=18000;
    private static final int HISTORY=20, CONTEXT_CHARS=800;
    static final class Utterance {
        final long id;
        final String text;
        Utterance(long id,String text){this.id=id;this.text=text;}
    }
    static final class Turn {
        final String phrase, context;
        final long heard, started;
        Turn(String phrase,String context,long heard,long started) {
            this.phrase=phrase;this.context=context;this.heard=heard;this.started=started;
        }
    }
    static final class Line {
        final String text;
        final boolean model;
        Line(String text,boolean model){this.text=text;this.model=model;}
    }
    private final ArrayDeque<String> history=new ArrayDeque<>();
    private String lastReply="";
    private long seen, next, heard;
    private long cooldown=COOLDOWN_MS;
    void pace(int seconds){cooldown=seconds==8||seconds==30?seconds*1000L:COOLDOWN_MS;}
    private String latest="";
    private Turn active, readyFor;
    private Line ready;

    // UI thread only. New final ASR events update the backlog; they do not
    // invalidate the in-flight reply merely because the streamer kept talking.
    void observe(Utterance event,long now) {
        if(event==null||event.id<=seen) return;
        seen=event.id;
        String phrase=bound(event.text);
        if(phrase.isEmpty()) return;
        remember("Стример: "+phrase);
        if(phrase.length()<8||!phrase.contains(" ")) return;
        latest=phrase;
        heard=now;
    }
    Turn begin(long now,boolean idle) {
        expire(now);
        if(!idle||active!=null||ready!=null||now<next||latest.isEmpty())return null;
        if(now-heard>=TTL_MS){latest="";return null;}
        StringBuilder context=new StringBuilder();
        Iterator<String> items=history.descendingIterator();
        while(items.hasNext()) {
            String line=items.next();
            if(context.length()+line.length()+1>CONTEXT_CHARS)break;
            context.insert(0,line+"\n");
        }
        active=new Turn(latest,context.toString(),heard,now);
        latest="";
        return active;
    }
    void retry(Turn t) {
        if(t!=active)return;
        active=null;
        if(latest.isEmpty()){latest=t.phrase;heard=t.heard;}
    }
    void complete(Turn t,String raw,long now) {
        if(t!=active)return;
        active=null;
        if(now-t.started>=TTL_MS)return;
        boolean model=russian(raw,t.phrase);
        String text=choose(t.phrase,raw);
        if(!text.isEmpty()){ready=new Line(text,model);readyFor=t;}
    }
    Line poll(long now,boolean speaking,boolean voiceAvailable) {
        expire(now);
        return !speaking&&voiceAvailable?ready:null;
    }
    boolean awaitingSpeech(){return ready!=null;}
    void delivered(Line line,boolean queued,long now) {
        if(line==null||line!=ready)return;
        ready=null;readyFor=null;
        if(queued){
            lastReply=line.text;
            next=now+cooldown;
            remember("Соведущий: "+line.text);
        }
    }
    void clear(){history.clear();latest="";active=null;ready=null;readyFor=null;lastReply="";seen=0;next=0;}
    int historySize(){return history.size();}
    private void expire(long now) {
        if(readyFor!=null&&now-readyFor.started>=TTL_MS){ready=null;readyFor=null;}
    }
    private void remember(String text) {
        if(history.size()==HISTORY)history.removeFirst();
        history.addLast(text);
    }
    static String bound(String text) {
        if(text==null)return "";
        String clean=text.replaceAll("[\\p{Cntrl}]+"," ").trim();
        return clean.substring(0,Math.min(clean.length(),220));
    }

    static boolean russian(String answer,String phrase){
        String a=answer.trim().toLowerCase(Locale.ROOT);
        if(a.length()<9 || a.length()>120 || !a.matches("[а-яё ,.!?—…-]+") ||
           !a.matches(".*[.!?…]$") || phrase.toLowerCase(Locale.ROOT).contains(a.replaceAll("[.!?…]+$",""))) return false;
        String source=" "+phrase.toLowerCase(Locale.ROOT).replaceAll("[^а-яё]+"," ").trim()+" ";
        String normalized=a.replaceAll("[^а-яё]+"," ").trim();
        if(normalized.contains(source.trim()) || !a.endsWith("?") ||
            (" "+normalized+" ").matches(".* (я|мне|меня|мой|видел|слышал) .*")) return false;
        int overlap=0, meaningful=0;
        for(String word:normalized.split(" ")){
            if(word.length()<4) continue;
            meaningful++;
            if(source.contains(" "+word+" ")) overlap++;
        }
        if(meaningful<2 || overlap*2>=meaningful) return false;
        String[] parts=a.split("\\s+");
        if(parts.length<3 || parts.length>18) return false;
        for(int i=1;i<parts.length;i++) if(parts[i].equals(parts[i-1])) return false;
        return true;
    }
    String choose(String phrase,String answer){
        String a=answer.trim();
        if(!russian(a,phrase)){
            String s=" "+phrase.toLowerCase(Locale.ROOT)+" ";
            if(s.contains(" побед")||s.contains(" выигра")) a="А какой момент решил исход?";
            else if(s.contains(" атак")||s.contains(" напад")) a="Интересно, чем ответит соперник?";
            else if(s.contains(" проигра")||s.contains(" ошиб")) a="Где ещё можно было повернуть игру?";
            else if(s.contains(" почему ")) a="Давай разберём, с чего всё началось.";
            else if(s.contains(" карт") && s.contains(" чат ")) a="Чат, вы бы выбрали эту карту ещё раз?";
            else if(s.contains(" подожд")||s.contains(" ждём")) a="Чего ждём, удобного момента?";
            else if(s.contains(" защит")||s.contains(" оборон")) a="А где сейчас слабое место в обороне?";
            else if(s.contains(" ресурс")||s.contains(" минерал")) a="На что лучше потратить запас?";
            else if(s.contains(" чат ")) a="Чат, какие у вас версии?";
            else return "";
        }
        if(lastReply.equalsIgnoreCase(a)) return "";
        return a;
    }
}
