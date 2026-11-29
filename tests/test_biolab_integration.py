"""Offline Microcosm source and real JS core tests; not Android device proof."""
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSET = ROOT / "app/src/main/assets/biolab/microcosm.html"

class BioLabIntegration(unittest.TestCase):
    def test_native_integration_and_scope(self):
        dashboard = (ROOT / "app/src/main/java/org/localpilot/android/HarnessDashboardActivity.java").read_text()
        panel = (ROOT / "app/src/main/java/org/localpilot/android/BioLabPanel.java").read_text()
        asset = ASSET.read_text()
        for token in ('"Микрокосм".equals(tab)', "new BioLabPanel(this,trainingWorker)",
                      "bioLab.stopSimulation()", "bioLab.pauseSimulation()", "bioLab.close()",
                      "bioLab.fileResult(result,data)"):
            self.assertIn(token, dashboard)
        for token in ('setBlockNetworkLoads(true)', 'setAllowFileAccess(false)',
                      'setAllowContentAccess(false)', 'setAllowUniversalAccessFromFileURLs(false)',
                      'student-homebrew-v1.weights.bin', 'POLICY_BYTES=35120',
                      'new FileInputStream(file)', 'localpilot-import', 'localpilot-stop',
                      'setDomStorageEnabled(true)', 'loadDataWithBaseURL(ASSET',
                      'getAssets().open("biolab/microcosm.html")'):
            self.assertIn(token, panel)
        for token in ('addJavascriptInterface(', 'dispatchGesture(', 'FileOutputStream(',
                      'pauseTimers('):
            self.assertNotIn(token, panel)
        self.assertIn("dataset.biolabReady='true'", asset)
        self.assertIn("fileRequest++;setRunning(false)", asset)
        self.assertIn("localStorage.setItem(saveKey", asset)
        self.assertIn("World.fromState(data.world)", asset)
        self.assertIn("restoreExperiment();\nsetTool", asset)

    def test_real_js_core_and_checkpoint(self):
        js = r"""
const assert = require('node:assert/strict');
const fs = require('node:fs');
const crypto = require('node:crypto');
const html = fs.readFileSync(process.argv[1], 'utf8');
const script = html.split('<script type="module">')[1].split('</script>')[0];
// Parse the full script and execute its actual model and world code, not a mock.
new Function(script);
const marker = 'const byId=id=>document.getElementById(id);';
assert.equal(script.split(marker).length, 2);
const {World,seededRandom,getDefaultPolicy,parsePolicy,POLICY_BYTES,STARTER_LPS2,DEFAULT_POLICY_SHA256} =
  new Function(script.split(marker)[0] + '\nreturn {World,seededRandom,getDefaultPolicy,parsePolicy,POLICY_BYTES,STARTER_LPS2,DEFAULT_POLICY_SHA256};')();
const bytes = Buffer.from(STARTER_LPS2,'base64');
assert.equal(POLICY_BYTES,35120);
assert.equal(bytes.length,POLICY_BYTES);
assert.equal(crypto.createHash('sha256').update(bytes).digest('hex'),DEFAULT_POLICY_SHA256);
const policy=getDefaultPolicy(), obs=[.1,.2,.3,.4,.5,.6];
const p=policy.forward(obs);
assert.equal(p.logits.length,6);
assert.ok(Math.abs(p.probabilities.reduce((a,b)=>a+b,0)-1)<1e-6);
assert.deepEqual(parsePolicy(bytes).forward(obs),p);
assert.throws(()=>parsePolicy(Buffer.alloc(POLICY_BYTES)));
assert.throws(()=>parsePolicy(bytes.subarray(0,20)));
const bad=Buffer.from(bytes);bad.writeFloatBE(NaN,20);
assert.throws(()=>parsePolicy(bad));
for(const seed of ['alpha','beta','gamma','delta']){
  const a=new World(seededRandom(seed)),b=new World(seededRandom(seed));
  const stages=new Set();
  for(let i=0;i<500;i++){
    if(i===100){a.brush('food',50,35);b.brush('food',50,35);}
    if(i===200){a.brush('stress',50,35);b.brush('stress',50,35);}
    const config={food:.52,stress:.26,mutation:.55};
    a.step(config);b.step(config);
    for(const c of a.cells)if(c)stages.add(c.stage);
  }
  assert.deepEqual(a.cells,b.cells);
  assert.deepEqual(a.food,b.food);
  assert.deepEqual(a.hazard,b.hazard);
  assert.deepEqual([...stages].sort(),[0,1,2]);
  assert.ok(a.mutations>0);
}

const config={food:.52,stress:.26,mutation:.55};
for(const seed of ['checkpoint-alpha','checkpoint-beta']){
  const original=new World(seededRandom(seed));
  for(let i=0;i<100;i++)original.step(config);
  original.brush('food',50,35);
  original.brush('stress',52,36);
  const serialized=JSON.stringify(original.exportState());
  const saved=JSON.parse(serialized);
  const restored=World.fromState(saved);
  assert.equal(JSON.stringify(restored.exportState()),serialized);
  for(let i=0;i<1000;i++){
    if(i===200){original.brush('clear',52,36);restored.brush('clear',52,36);}
    original.step(config);restored.step(config);
  }
  assert.equal(JSON.stringify(original.exportState()),JSON.stringify(restored.exportState()));
  assert.throws(()=>World.fromState({...saved,rngState:1.5}));
  assert.throws(()=>World.fromState({...saved,food:[NaN]}));
  assert.throws(()=>World.fromState({...saved,policy:'A'.repeat(saved.policy.length)}));
  assert.throws(()=>World.fromState({...saved,engineVersion:2}));
  assert.throws(()=>World.fromState({...saved,cells:Array(saved.cells.length)}));
  const invalid=JSON.parse(serialized);
  invalid.cells[invalid.cells.findIndex(Boolean)].offsets[0]=4;
  assert.throws(()=>World.fromState(invalid));
  assert.equal(JSON.stringify(saved),serialized);
}
// A non-default but structurally valid policy must also be carried exactly.
const altered=Buffer.from(bytes);
altered.writeFloatBE(.125,20);
const custom=new World(seededRandom('custom-policy'),parsePolicy(altered));
assert.equal(custom.exportState().policy,altered.toString('base64'));
assert.equal(World.fromState(custom.exportState()).exportState().policy,altered.toString('base64'));
assert.throws(()=>new World().exportState());
console.log('BIOLAB_STATE_PASS: two 1000-tick continuations, malformed rejection, policy provenance');

console.log('BIOLAB_HOST_PASS: deterministic worlds, stages, real inference, strict LPS2');
"""
        subprocess.run(["node", "-e", js, str(ASSET)], check=True, timeout=120)

if __name__ == "__main__":
    unittest.main()
