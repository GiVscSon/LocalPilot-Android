package org.localpilot.shared;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Shared native StudentPolicyNet inference for the quantized Microcosm observation grid.
 * No NES replay, no policy mutation, no input commands. Each table belongs to one LPS2.
 */
public final class BioLabNativePolicy {
 public static final int ACTIONS=6, BINS=4*4*4*4*5*5, BYTES=BINS*ACTIONS*Float.BYTES;
 private BioLabNativePolicy(){}
 public static byte[] compute(StudentPolicyNet model,BooleanSupplier cancelled){
  if(model==null||model.actionCount!=ACTIONS||cancelled==null)throw new IllegalArgumentException("Six-action LPS2 required");
  ByteBuffer table=ByteBuffer.allocate(BYTES).order(ByteOrder.BIG_ENDIAN);
  float[] obs=new float[StudentPolicyNet.INPUT];
  for(int food=0;food<4;food++)for(int hazard=0;hazard<4;hazard++)
   for(int energy=0;energy<4;energy++)for(int light=0;light<4;light++)
    for(int kin=0;kin<5;kin++)for(int rivals=0;rivals<5;rivals++){
     if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new CancellationException("BioLab STOP");
     obs[0]=food/3f;obs[1]=hazard/3f;obs[2]=kin/4f;obs[3]=rivals/4f;
     obs[4]=energy/3f;obs[5]=light/3f;
     float[] hidden=model.forward(obs,63).h2();
     // Raw actor logits are required: JavaScript applies actual legal masks
     // and inherited offsets afterwards, and draws exactly one world RNG value.
     for(int a=0;a<ACTIONS;a++){
      float v=model.ba[a];
      for(int j=0;j<StudentPolicyNet.HIDDEN;j++)v+=model.wa[a*StudentPolicyNet.HIDDEN+j]*hidden[j];
      if(!Float.isFinite(v))throw new IllegalArgumentException("Nonfinite native logit");
      table.putFloat(v);
     }
    }
  return table.array();
 }
}
