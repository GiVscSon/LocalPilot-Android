"""Host integration test for the shared Java CPU policy -> live BioLab world.
Requires Java 17+ and Node.js. No Android/physical-device acceptance claim.
"""
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]
SHARED=ROOT/"shared/src/main/java/org/localpilot/shared"
HTML=ROOT/"app/src/main/assets/biolab/microcosm.html"

class NativeBioLab(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java") and shutil.which("node"),"JDK and Node required")
    def test_actual_native_logits_and_world(self):
        with tempfile.TemporaryDirectory() as directory:
            d=pathlib.Path(directory)
            harness=d/"NativeCheck.java"
            harness.write_text("""import java.nio.file.*;
import java.util.concurrent.CancellationException;
import org.localpilot.shared.*;
public class NativeCheck {
 public static void main(String[] args)throws Exception {
  StudentPolicyNet net=StudentPolicyNet.load(Path.of(args[0]));
  String before=net.sha256();
  byte[] table=BioLabNativePolicy.compute(net,()->false);
  if(table.length!=153600||!before.equals(net.sha256()))throw new AssertionError("shape/mutation");
  try { BioLabNativePolicy.compute(net,()->true); throw new AssertionError("STOP"); }
  catch(CancellationException expected){}
  try { BioLabNativePolicy.compute(new StudentPolicyNet(7,1),()->false); throw new AssertionError("wrong actions"); }
  catch(IllegalArgumentException expected){}
  Files.write(Path.of(args[1]),table);
 }
}""",encoding="utf-8")
            node=d/"check.cjs"
            node.write_text("""const fs=require('fs'),assert=require('node:assert/strict');
const html=fs.readFileSync(process.argv[2],'utf8');
const core=html.split('<script type="module">')[1].split('const byId=id=>document.getElementById(id);')[0];
const api=new Function(core+'\\nreturn {World,seededRandom,parsePolicy,getDefaultPolicy,policySource,nativePolicyTables};')();
const base=api.getDefaultPolicy();
if(process.argv[3]==='extract'){
 fs.writeFileSync(process.argv[4],api.policySource.get(base));process.exit(0);
}
const b=fs.readFileSync(process.argv[4]);assert.equal(b.length,153600);
const table=Float32Array.from({length:38400},(_,i)=>b.readFloatBE(i*4));
let max=0;
for(let key=0;key<6400;key++){
 let k=key;const rivals=k%5;k=Math.floor(k/5);const kin=k%5;k=Math.floor(k/5);
 const light=k%4;k=Math.floor(k/4);const energy=k%4;k=Math.floor(k/4);const hazard=k%4;k=Math.floor(k/4);
 const food=k%4;const expected=base.forward([food/3,hazard/3,kin/4,rivals/4,energy/3,light/3]).logits;
 for(let a=0;a<6;a++)max=Math.max(max,Math.abs(expected[a]-table[key*6+a]));
}
assert.ok(max<=2e-6,'native parity '+max);
const native=api.parsePolicy(api.policySource.get(base));
api.nativePolicyTables.set(native,table);
let decisions=0;
for(const seed of ['native-alpha','native-beta']){
 const a=new api.World(api.seededRandom(seed),base),n=new api.World(api.seededRandom(seed),native);
 assert.deepEqual(a.exportState(),n.exportState());
 for(let t=0;t<80;t++){const c={food:.52,stress:.26,mutation:.55};a.step(c);n.step(c);}
 assert.deepEqual(n.exportState(),a.exportState());
 assert.ok(n.nativeDecisions>0);decisions+=n.nativeDecisions;
}
console.log(JSON.stringify({result:'NATIVE_BIOLAB_HOST_PASS',bins:6400,maxLogitError:max,decisions,ticks:160,weightsTrained:false,androidDeviceVerified:false}));
""",encoding="utf-8")
            weights=d/"starter.lps2"
            table=d/"table.bin"
            subprocess.run(["node",str(node),str(HTML),"extract",str(weights)],check=True,timeout=60)
            subprocess.run(["javac","-d",str(d),str(SHARED/"StudentPolicyNet.java"),str(SHARED/"BioLabNativePolicy.java"),str(harness)],check=True,timeout=60)
            subprocess.run(["java","-cp",str(d),"NativeCheck",str(weights),str(table)],check=True,timeout=60)
            subprocess.run(["node",str(node),str(HTML),"compare",str(table)],check=True,timeout=120)

if __name__=="__main__":unittest.main()
