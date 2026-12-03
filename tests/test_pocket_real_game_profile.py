"""Host-only Pocket pin/sampler tests; synthetic fixtures, never gameplay evidence."""
import sys
import unittest
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tools"))
import run_real_nes_vision_acceptance as game
import run_g4_decision_experiment as experiment
import summarize_g4_experiment as summary

class PocketProfileTest(unittest.TestCase):
    def tearDown(self):
        game.select_model("qwen35")

    def test_pinned_weight_identity(self):
        game.select_model("pocket")
        self.assertEqual(game.REPO,"taobao-mnn/MNN-Pocket-0.3B-GGUF")
        self.assertEqual(game.MODEL,"MNN-Pocket-0.3B-Instruct-Q4_1.gguf")
        self.assertEqual(game.REVISION,"791b7e92fa790a5ca5bbd7604feb1ce1d2429d14")
        self.assertEqual(game.FILES[game.MODEL],(191896672,"a281c127e388b16537fd3f5d31ab32d3f87739e6dc514ac1093c80d9eac8d097"))

    def test_pocket_pin_matches_android_catalogue(self):
        game.select_model("pocket")
        catalogue=(Path(__file__).resolve().parents[1]/
                   "model-lab/src/main/java/org/localpilot/android/ModelLabPresetCatalog.java").read_text()
        self.assertIn(game.REVISION,catalogue)
        self.assertIn(game.FILES[game.MODEL][1],catalogue)
        self.assertIn(str(game.FILES[game.MODEL][0])+"L",catalogue)

    def test_native_greedy_receipts_are_required_and_no_fake_rng_seed(self):
        line="I LocalPilotNative: controller_sampler=REQUESTED temperature=0.00 top_k=20 top_p=0.80 repeat=1.18 presence=0.00 seed=0 greedy=1\n"
        self.assertEqual(len(game.verified_controller_settings(line*2,"pocket",2)),2)
        with self.assertRaises(ValueError):
            game.verified_controller_settings(line.replace(" greedy=1","")*2,"pocket",2)
        with self.assertRaises(ValueError):
            game.verified_controller_settings(line*2,"pocket",3)

    def test_stop_receipts_must_belong_to_the_same_frame_and_hash(self):
        raw=('phase=REQUESTED frame=95 hash=100\n'
             'phase=FINISHED frame=95 hash=1000\n'
             'phase=FINISHED frame=195 hash=100\n'
             'phase=FINISHED frame=95 hash=100\n')
        self.assertEqual(game.exact_stop_phases(raw,95,'100'),['REQUESTED','FINISHED'])
        self.assertEqual(game.exact_stop_phases(raw,95,'1000'),['FINISHED'])
        self.assertEqual(game.exact_stop_phases(raw,94,'100'),[])

    def test_resume_requires_exact_saved_real_game_boundary(self):
        saved=dict(romSha256=game.ROM_SHA,frame=228,hash=-1,saveSha256='b'*64)
        state=dict(state=1,score=100)
        previous=dict(epoch='1',modelId='pocket',afterFrame=228,afterHash='4294967295',gameAfter=state)
        resumed=dict(epoch='2',modelId='pocket',beforeFrame=228,beforeHash='4294967295',gameBefore=state)
        self.assertEqual(game.verified_resume_link(saved,previous,resumed)['score'],100)
        for changes in (dict(beforeFrame=15),dict(beforeHash='117'),dict(epoch='1'),
                        dict(modelId='other'),dict(gameBefore=dict(state=1,score=0)),
                        dict(gameBefore=dict(state=0,score=100))):
            with self.subTest(changes=changes),self.assertRaises(ValueError):
                game.verified_resume_link(saved,previous,dict(resumed,**changes))
        for changes in (dict(romSha256='a'*64),dict(frame=212),dict(hash=0)):
            with self.subTest(changes=changes),self.assertRaises(ValueError):
                game.verified_resume_link(dict(saved,**changes),previous,resumed)
        with self.assertRaises(ValueError):
            game.verified_resume_link(saved,previous,dict(resumed,gameBefore=dict(state=0,score=100)))

    def test_manual_handover_requires_direction_ram_and_current_epoch(self):
        before=dict(epoch='2',afterFrame=229,afterHash='44',gameAfter=dict(state=1,x=120,lives=3))
        saved=dict(romSha256=game.ROM_SHA,frame=277,hash=-50,observation=dict(state=1,x=103,lives=3))
        ack=('2','LEFT','234','265','155')
        self.assertEqual(game.verified_manual_move(before,saved,ack)['afterX'],103)
        for invalid in (('1',*ack[1:]),(ack[0],'RIGHT',*ack[2:]),(*ack[:3],'240','155'),
                        (*ack[:3],'300','155'),(*ack[:4],'0')):
            with self.subTest(ack=invalid),self.assertRaises(ValueError):
                game.verified_manual_move(before,saved,invalid)
        for observation in (dict(state=1,x=120,lives=3),dict(state=0,x=103,lives=3),dict(state=1,x=103,lives=2)):
            with self.subTest(observation=observation),self.assertRaises(ValueError):
                game.verified_manual_move(before,dict(saved,observation=observation),ack)

    def test_manual_ram_requires_exact_rom_and_bounded_values(self):
        mem=[0]*16
        for offset,value in ((0,1),(6,103),(7,200),(10,3)):mem[offset]=value
        machine=dict(cpu=dict(mem=mem))
        self.assertEqual(game.observe_saved_void_lancer(game.ROM_SHA,machine),dict(state=1,x=103,y=200,lives=3))
        with self.assertRaises(ValueError):game.observe_saved_void_lancer('a'*64,machine)
        mem[6]=1000
        with self.assertRaises(ValueError):game.observe_saved_void_lancer(game.ROM_SHA,machine)

    def test_visible_journal_rejects_stale_records_and_non_journal_status_text(self):
        rows=[{},dict(button='A',afterFrame=245,gameAfter=dict(score=100,lives=3))]
        visible=('Журнал NES · подтверждённых ходов: 2\nПоследний ход: A · кадр 245\n'
                 'VOID LANCER · ИГРА · счёт 100 · жизни 3 · этап 1\n'
                 'Записи не используются для обучения модели.')
        self.assertEqual(game.verified_visible_journal([visible],rows)['score'],100)
        for old,new in (('ходов: 2','ходов: 20'),('кадр 245','кадр 2450'),
                        ('счёт 100','счёт 0'),('жизни 3','жизни 30'),('VOID LANCER','другая игра')):
            with self.subTest(field=old),self.assertRaises(ValueError):
                game.verified_visible_journal([visible.replace(old,new)],rows)
        with self.assertRaises(ValueError):
            game.verified_visible_journal(visible.splitlines(),rows)

    def test_bound_model_requires_full_digest_and_matching_id(self):
        sha='a281c127e388b165'+'a'*49
        visible=(f'Установлена: import:{sha[:16]}\nSHA-256 {sha}\nBOUND: назначена NES\n'
                 'Инференс и пригодность к игре проверяются отдельно.')
        self.assertEqual(game.verified_bound_model([visible],sha)['modelSha256'],sha)
        for old,new in ((sha,sha[:-1]),('import:'+sha[:16],'import:'+'0'*16),
                        ('BOUND: назначена NES','Не привязана к NES')):
            with self.subTest(field=old),self.assertRaises(ValueError):
                game.verified_bound_model([visible.replace(old,new)],sha)
        with self.assertRaises(ValueError):
            game.verified_bound_model(visible.splitlines(),sha)

    def test_vision_needs_exact_pixel_routes_and_native_prefill(self):
        rows=[dict(beforeFrame=15,beforeHash="123"),dict(beforeFrame=31,beforeHash="456")]
        pixels="profile=GAME_PIXELS frame=15 hash=123\nprofile=GAME_PIXELS frame=31 hash=456"
        timing="phase=vision_prefill event=end elapsed_ms=200\n"*2
        self.assertEqual(game.verify_game_pixels(pixels,timing,rows),[200,200])
        for observation,native in ((pixels.replace("GAME_PIXELS","GAME_RAM",1),timing),
                                   (pixels.replace("456","999"),timing),(pixels,""),
                                   (pixels,timing.replace("event=end","event=begin"))):
            with self.assertRaises(ValueError):
                game.verify_game_pixels(observation,native,rows)

    def test_manual_gameplay_checkpoint_not_counted_as_model_start(self):
        saved=dict(romSha256=game.ROM_SHA,frame=94,hash=-14,
                   observation=dict(state=1,x=120,y=200,lives=3))
        proof=game.verified_manual_checkpoint(saved,("2000","60","90","1234"))
        row=dict(epoch="2000",beforeFrame=94,beforeHash=str((-14)&0xffffffff),
                 gameBefore=dict(state=1),button="A")
        game.verify_gameplay_checkpoint_entry(proof,row)
        for override in (dict(beforeFrame=95),dict(beforeHash="1234"),
                         dict(epoch="2001"),dict(button="START"),dict(gameBefore=dict(state=0))):
            with self.assertRaises(ValueError):
                game.verify_gameplay_checkpoint_entry(proof,dict(row,**override))
        for override in (dict(romSha256="a"*64),dict(hash=0),dict(frame=89),
                         dict(observation=dict(state=0,x=0,y=0,lives=0))):
            with self.assertRaises(ValueError):
                game.verified_manual_checkpoint(dict(saved,**override),("2000","60","90","1234"))

    def test_priority_cohort_preserves_productive_comparators(self):
        self.assertEqual(summary.MODELS,("pocket","qwen35","lfm1200"))
        self.assertIn("pocket",game.MODEL_PROFILES)
        # Excluded from expensive *selection* only; model not removed from registry.
        self.assertIn("lfm350",game.MODEL_PROFILES)

    def test_stochastic_models_still_reject_replayed_native_seeds(self):
        line="I LocalPilotNative: controller_sampler=LFM2_TEXT temperature=0.10 top_k=50 top_p=1.00 repeat=1.05 presence=0.00 seed=42\n"
        with self.assertRaises(ValueError):
            game.verified_controller_settings(line*2,"lfm350",2)

if __name__=="__main__":
    unittest.main()
