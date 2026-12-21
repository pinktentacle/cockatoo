// Engine_Cockatoo — a cockatoo that learns what it hears and sews it back.
//
// What the teacher plays (the microphone, a whistler, a piano, a drummer,
// the sounds of the house) goes into the cockatoo's memory: sixteen seconds
// of tape. When the cockatoo talks, Concat2 speaks (concatenative synthesis
// by Nick Collins, in sc3-plugins): a guide sound is cut into frames of
// 256 samples; each frame's loudness, zero crossings, brightness and
// spectral tilt are compared with every frame of the memory, and the
// closest is played from there for a while, then the next is chosen. The
// guide is the memory itself when the cockatoo recites, so it repeats what
// it heard, more or less faithfully; or the teacher as they play, so it
// sings along with pieces of what it knows.
//
// Concat2 is never frozen here. Freezing stops its store but not its
// index of features, so after a freeze the features no longer lie over
// the sound they were taken from. Instead its store is fed, sample by
// sample, with the memory as a head goes round it (a tape loop that
// always turns): what the teacher plays during a lesson is written at the
// head and fed through at once, the rest is read back as the head passes.
// So the store is always the memory, and a lesson can be recited as soon
// as it ends.
//
// THE MICROPHONE IS BROUGHT UP. A phone's microphone, with no gain control
// of its own, taught lessons far quieter than the demo teachers', mostly
// under Concat2's threshold (`thresh`, 0.004 on its loudness feature,
// log10(1 + 9 * peak^2): a frame whose peak is under -30 dBFS is neither
// matched nor played), so the cockatoo learnt little from it. So the
// microphone, and only it, is levelled before it goes anywhere: into the
// memory, the echo, the guide when it sings along, and the level the
// script reads. The gain is the largest that keeps the room's floor at
// -46 dBFS or under (so that its noise stays under the threshold, and the
// silences between the teacher's sounds stay silent in the cockatoo's
// voice) and the teacher's slow level at 0.15 or under (meant to bring
// its peaks near the demo teachers'), by 30 dB at most and never down.
// The floor is the level's low: it falls at once, rises 6 dB a second but
// not while something stands 12 dB out of it (unless that lasts three
// seconds: then it is the room), and it is held during a lesson, so the
// room does not move the gain under a lesson. The teacher's level follows
// a louder sound at once (it is read slowly enough that a tap on the
// phone counts for little) and comes down, in some three seconds, only
// while the teacher plays into the microphone: in a silence nothing
// rises, so the room's noise is never pumped up, and whatever the gain
// does, the room stays under its -46 dBFS. A peak the gain did not expect
// is rounded off (softclip: straight up to -6 dBFS). The memory is
// levelled as it is written, not after the lesson: Concat2's store is fed
// from it while the lesson is taught, and the lesson can be said at once;
// the echo and the live guide need the same gain anyway. The threshold
// and the weight of loudness are left as they were: the microphone's
// lessons now lie where the demo teachers' do, and so does its live
// sound, the guide when it sings along. The script tells the teacher from
// the room with in_floor, the room as it goes into the memory. The demo
// teachers do not go through any of this.
//
//   lesson(pos)                    the head goes to pos (s) and the cockatoo listens
//   occ(map)                       which of the 320 slots of a twentieth of a second hold a lesson
//                                  ("0"/"1" each): the head goes round only those
//   teach(on)                      0: it stops listening
//   along(x)                       the teacher as the guide (0..1): it sings along
//   mic(on), micgain(x)            the microphone is the teacher (micgain: before it is levelled)
//   match(len, rand)               how long each piece plays; how much chance in the choice
//   weights(zcr, loud, bright, tilt)
//   focus(from, len)               Concat2 looks only there (s), or everywhere (len 0)
//   say(which, pos, span, tempo, amp, wob, transpose)
//                                  a guide from the memory (0) or the echo (1)
//   hush()                         the guides stop
//   erase(pos, dur), forget()
//   keep(path), recall(path)       the memory to and from a file (not "load": norns has engine.load)
//   whistle(freq, amp, glide, vib), whistle_end()
//   piano(freq, vel, dur)
//   drum(i, vel)                   the 808: 1 BD 2 SD 3 CH 4 OH 5 CP 6 LT 7 MT 8 HT 9 RS 10 CB
//   house(kind, x)                 1 the telephone 2 the doorbell 3 the microwave 4 the kettle 5 the door
//   beak(x), pitch(semitones), teacher_level(x), cockatoo_level(x), room(x), level(x)
//
//   polls: in_amp, voice_amp, head (s), echo (s), in_floor, sent together 20 times a second
//   (in_floor: the room's floor under the microphone as it goes into the memory, 0 when
//   the microphone is off; /cockatoo/state carries after them the microphone's gain)

Engine_Cockatoo : CroneEngine {
	classvar <seconds = 16, <echoSeconds = 8;
	classvar <slots = 320;
	// the microphone's levelling: the room's floor brought to -46 dBFS at
	// most, the teacher's slow level to 0.15 at most, by 30 dB at most
	classvar <roomLevel = 0.005, <teachLevel = 0.15, <maxLift = 31.6;
	var <mem, echo, imap, occ, nxt, kit, teachBus, ctlBus, voiceBus, grp, grpT, grpS, core, mix, whistler, osc, polls, frames, sr;

	*new { arg context, doneCallback;
		^super.new(context, doneCallback);
	}

	alloc {
		var s = context.server;
		var names = ["BD", "SD", "CH", "OH", "CP", "LT", "MT", "HT", "RS", "CB"];
		sr = s.sampleRate ? 48000;
		// Concat2 rounds its store down to whole frames of 256: the memory is
		// made the same length, so the two go round together
		frames = (sr * seconds / 256).floor.asInteger * 256;
		mem = Buffer.alloc(s, frames, 1);
		imap = Buffer.alloc(s, frames div: 256, 1);
		occ = Buffer.alloc(s, slots, 1);
		nxt = Buffer.alloc(s, slots, 1);
		echo = Buffer.alloc(s, (sr * echoSeconds).asInteger, 1);
		kit = names.collect({ arg n; Buffer.read(s, "/home/we/dust/audio/common/808/808-" ++ n ++ ".wav") });
		teachBus = Bus.audio(s, 1);
		ctlBus = Bus.audio(s, 1);
		voiceBus = Bus.audio(s, 1);

		SynthDef(\cockatoo_core, {
			var n = \frames.ir(768000), store = \store.ir(16), sf = \slotframes.ir(2400);
			var mem = \mem.ir(0), imap = \imap.ir(0), sr = SampleRate.ir;
			var teachNow = \teach.kr(0);
			var teach = teachNow.lag(0.008);
			// a control block ago: where the head was, and the room's floor
			var fb = LocalIn.kr(2);
			// THE MICROPHONE, LEVELLED (see the header). It is heard all the
			// time, so its room is known before a lesson; its gain is used
			// only while it is the teacher. Its level is read slowly (a tap
			// on the phone counts for little, a syllable fully).
			var mic = SoundIn.ar(0) * \micgain.kr(2).lag(0.1);
			var on = \mic.kr(0);
			var micOn = on.lag(0.05);
			var lvl = A2K.kr(Amplitude.ar(mic, 0.1, 0.5)).max(1e-6);
			// something stands out of the room, and for how long
			var plays = lvl > (fb[1] * 4);
			var held = Sweep.kr(1 - plays, plays);
			// the room's floor, in dB: it falls at once, rises 6 dB a second
			// while nothing stands out of it (or something has for three
			// seconds: then it is the room); held during a lesson. It starts
			// at -60 dBFS, a phone in a quiet room.
			var still = 1 - teachNow;
			var room = Slew.kr(Select.kr(Sweep.kr(0, 1) < 0.5, [lvl.ampdb.max(-80), -60]),
				6 * still * (plays < 1).max(held > 3), 100 * still).dbamp;
			// the teacher's level: up at once, down (in some three seconds)
			// only while it plays into the microphone, held otherwise
			var top = PeakFollower.kr(lvl * on, Select.kr(on * plays, [1, (-1 / (3 * ControlRate.ir)).exp]));
			// the gain: the room under roomLevel, the teacher under teachLevel,
			// never down; it falls fast (a louder teacher) and rises gently
			var lift = LagUD.kr((roomLevel / room).min(teachLevel / top.max(1e-6)).clip(1, maxLift), 0.3, 0.03);
			var src = In.ar(\tin.ir(0)) + ((mic * lift).softclip * micOn);
			// the head goes round the memory but only over what it holds, so
			// that all of it is in Concat2's store; a lesson moves it first to
			// where the lesson is to be written
			var was = fb[0];
			var slot = (was / sf).floor;
			var occ = BufRd.kr(1, \occ.ir(0), slot, 1, 1);
			var nxt = BufRd.kr(1, \nxt.ir(0), slot, 1, 1);
			var jump = \t_jump.tr(0);
			var skip = (occ < 0.5) * (nxt >= 0) * (teachNow < 0.5);
			var p = Phasor.ar(jump + skip, 1, 0, n, Select.kr(jump > 0, [nxt, \jumpto.kr(0)]));
			// where Concat2 is writing in its store: it started with this synth
			// and is never frozen
			var w = Phasor.ar(0, 1, 0, n);
			var old = BufRd.ar(1, mem, p, 1, 1);
			var feed = (old * (1 - teach)) + (src * teach);
			var e = Phasor.ar(0, 1, 0, BufFrames.ir(\echo.ir(0)));
			var flen = \flen.kr(0), sa, ago, seekstart, seekdur, guide, voice;
			LocalOut.kr([A2K.kr(p), room]);
			BufWr.ar(feed, mem, p, 1);
			BufWr.ar(src, \echo.ir(0), e, 1);
			// for each frame of the memory, where it last went into the store
			BufWr.ar(w, imap, p / 256, 1);
			// the search: everything, or only the stretch being recited
			sa = BufRd.kr(1, imap, \ffrom.kr(0) * sr / 256, 1, 1);
			ago = (A2K.kr(w) - sa).wrap(0, n) / sr;
			seekstart = Select.kr(flen > 0, [store, (ago + 0.03).min(store)]);
			seekdur = Select.kr(flen > 0, [store, (flen + 0.06).min(store)]);
			guide = In.ar(\cin.ir(0)) + (src * \along.kr(0).lag(0.05));
			voice = Concat2.ar(guide, feed, store, seekstart, seekdur, \mlen.kr(0.06), 0,
				\zcrw.kr(150), \lmsw.kr(1), \scw.kr(8), \stw.kr(0.5), \rand.kr(0), \thresh.kr(0.004));
			// (Amplitude.kr on an audio input runs its times 64 times too fast;
			// the teacher's level falls fast, for the words to part where it
			// falls quiet for a fifth of a second). Then the room as it goes
			// into the memory (0 when the microphone is off: the script hears
			// the teacher only where it stands out of it) and the microphone's
			// gain.
			SendReply.kr(Impulse.kr(20), '/cockatoo/state', [
				A2K.kr(Amplitude.ar(src, 0.002, 0.01)), A2K.kr(Amplitude.ar(voice, 0.005, 0.1)),
				A2K.kr(p) / sr, A2K.kr(e) / sr, room * lift * micOn, lift]);
			Out.ar(\vout.ir(0), voice);
		}).add;

		// the guide, read from the memory or the echo of the teacher: span
		// seconds of it in span / tempo, stretched by Warp1 when it is not
		// at its own pace so that its pitch (which Concat2 matches) stays;
		// transposed, it asks for higher or lower pieces
		SynthDef(\cockatoo_say, {
			var buf = \buf.ir(0), span = \span.ir(1), tempo = \tempo.ir(1), start = \pos.ir(0);
			var dur = span / tempo;
			var tr = \transpose.ir(1) * (1 + (LFNoise2.kr(3) * \wob.ir(0)));
			var env = EnvGen.ar(Env([0, 1, 1, 0], [0.01, (dur - 0.02).max(0.001), 0.01]), doneAction: 2);
			var off = EnvGen.kr(Env.asr(0, 1, 0.04), \gate.kr(1), doneAction: 2);
			var direct = PlayBuf.ar(1, buf, BufRateScale.ir(buf), 1, start * BufSampleRate.ir(buf), 1);
			var ptr = ((start + Line.kr(0, span, dur)) / BufDur.ir(buf)).wrap(0, 1);
			var warp = Warp1.ar(1, buf, ptr, tr, 0.08, -1, 6, 0.05, 4);
			var bent = (((tempo - 1).abs > 0.02) + ((\transpose.ir(1) - 1).abs > 0.005) + (\wob.ir(0) > 0.0005)) > 0;
			Out.ar(\out.ir(0), Select.ar(bent, [direct, warp]) * env * off * \amp.ir(1));
		}).add;

		// the room: the teacher on the left, the cockatoo on the right. The
		// beak narrows the cockatoo's voice to the band a bird's syrinx and
		// tongue give an imitation, with a nasal peak near 2.3 kHz.
		SynthDef(\cockatoo_mix, {
			var teacher = In.ar(\tin.ir(0)) * \tamp.kr(0.8).lag(0.1);
			var v = In.ar(\vin.ir(0));
			var b = \beak.kr(0.35).lag(0.1), pitch = \pitch.kr(0).lag(0.05);
			var sig, wet;
			v = Select.ar(pitch.abs > 0.05, [v, PitchShift.ar(v, 0.07, pitch.midiratio, 0, 0.003)]);
			v = HPF.ar(v, 30 + (270 * b));
			v = LPF.ar(v, 15000 - (8000 * b));
			v = v + BPF.ar(v, 2300, 0.8, 1.5 * b);
			v = v * \vamp.kr(0.9).lag(0.1);
			sig = Pan2.ar(teacher, -0.45) + Pan2.ar(v, 0.35);
			wet = FreeVerb2.ar(sig[0], sig[1], 1, 0.6, 0.5);
			sig = sig + (wet * \room.kr(0.2).lag(0.1));
			sig = Limiter.ar(sig * \level.kr(1).lag(0.1), 0.9, 0.01);
			Out.ar(\out.ir(0), sig);
		}).add;

		// ---------------------------------------------------------- the teachers

		// a whistler: a sine with the breath around it, gliding between notes
		SynthDef(\cockatoo_whistle, {
			var f = Lag.kr(\freq.kr(1500), \glide.kr(0.04));
			var a = Lag.kr(\amp.kr(0), 0.02);
			var vib = SinOsc.kr(5.2 + LFNoise1.kr(0.5), 0, \vib.kr(0).lag(0.25));
			var fr = f * (1 + vib + (LFNoise2.kr(6) * 0.0025));
			var tone = SinOsc.ar(fr) + SinOsc.ar(fr * 2, 0, 0.025);
			var air = BPF.ar(WhiteNoise.ar, fr, 0.15, 0.35) + HPF.ar(WhiteNoise.ar(0.012), 4000);
			var env = EnvGen.kr(Env.asr(0.005, 1, 0.08), \gate.kr(1), doneAction: 2);
			Out.ar(\out.ir(0), (tone + (air * (0.4 + a))) * a * env * 0.28);
		}).add;

		// a piano: two strings a key, stiff (their partials a little sharp),
		// struck an eighth of the way along, the upper partials dying sooner
		SynthDef(\cockatoo_piano, {
			var freq = \freq.ir(440), vel = \vel.ir(0.7), dur = \dur.ir(0.5);
			var t60 = (7 * ((261.6 / freq) ** 0.55)).clip(0.8, 12);
			var tilt = 1.1 + (1.1 * (1 - vel));
			var sig = Mix.fill(10, { arg i;
				var k = i + 1;
				var fk = freq * k * (1 + (0.00035 * k * k)).sqrt;
				var a = (k ** tilt.neg) * (((k * pi / 7.5).sin.abs) + 0.15);
				var env = EnvGen.ar(Env.perc(0.002, t60 / (1 + (0.35 * i)), 1, -5));
				SinOsc.ar(fk * [0.9993, 1.0007], 0, a * 0.5).sum * env * (fk < 16000)
			});
			var thump = LPF.ar(WhiteNoise.ar * EnvGen.ar(Env.perc(0.0005, 0.012)), 1200 + (3000 * vel)) * 0.15 * vel;
			var damper = EnvGen.ar(Env([1, 1, 0], [dur, 0.18], [0, -3]), doneAction: 2);
			Out.ar(\out.ir(0), (sig + thump) * damper * vel * 0.36);
		}).add;

		SynthDef(\cockatoo_drum, {
			var buf = \buf.ir(0);
			var sig = PlayBuf.ar(1, buf, BufRateScale.ir(buf) * \rate.ir(1), doneAction: 2);
			Out.ar(\out.ir(0), sig * \amp.ir(0.5));
		}).add;

		// the house. An old telephone: a clapper between two small bells,
		// twenty strokes a second, ring-ring
		SynthDef(\cockatoo_phone, {
			var on = EnvGen.ar(Env([0, 1, 1, 0, 0, 1, 1, 0], [0.005, 0.39, 0.005, 0.2, 0.005, 0.39, 0.005]));
			var a = Klank.ar(`[[1, 2.32, 4.25, 6.63] * 1180, [1, 0.6, 0.35, 0.2], [0.35, 0.2, 0.12, 0.08]], Impulse.ar(20, 0) * on);
			var b = Klank.ar(`[[1, 2.32, 4.25, 6.63] * 1235, [1, 0.6, 0.35, 0.2], [0.35, 0.2, 0.12, 0.08]], Impulse.ar(20, 0.5) * on);
			Line.kr(0, 0, 1.6, doneAction: 2);
			Out.ar(\out.ir(0), (a + b) * 0.6);
		}).add;

		// a doorbell: two chime bars, ding then dong (a free bar's modes)
		SynthDef(\cockatoo_doorbell, {
			var ex = LPF.ar(Impulse.ar(0), 6000) * 0.3;
			var bar = { arg x, f; Klank.ar(`[[1, 2.756, 5.404, 8.933] * f, [1, 0.35, 0.15, 0.06], [2.4, 1.0, 0.45, 0.2]], x) };
			var sig = bar.(ex, 659.3) + bar.(DelayN.ar(ex, 0.6, 0.55), 523.3);
			Line.kr(0, 0, 3.4, doneAction: 2);
			Out.ar(\out.ir(0), sig * 1.0);
		}).add;

		// a microwave's three beeps
		SynthDef(\cockatoo_beep, {
			var g = EnvGen.ar(Env([0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0],
				[0.003, 0.26, 0.003, 0.22, 0.003, 0.26, 0.003, 0.22, 0.003, 0.26, 0.003]), doneAction: 2);
			var f = \x.ir(2000);
			var sig = LPF.ar(Pulse.ar(f, 0.5), 5000) + Ringz.ar(Pulse.ar(f, 0.5, 0.02), f * 2.1, 0.01);
			Out.ar(\out.ir(0), sig * g * 0.45);
		}).add;

		// a kettle coming to the boil: its whistle rises, a second one joins
		SynthDef(\cockatoo_kettle, {
			var t = Line.kr(0, 1, 3, doneAction: 2);
			var f = (1100 + (700 * t.sqrt)) * (1 + (LFNoise2.kr(14) * 0.006));
			var a = EnvGen.kr(Env([0, 0.3, 1, 1, 0], [0.5, 1.0, 1.3, 0.2]));
			var tone = SinOsc.ar(f) + SinOsc.ar(f * 1.19, 0, 0.5 * (t > 0.5));
			var air = BPF.ar(WhiteNoise.ar, f, 0.08, 0.6) + BPF.ar(PinkNoise.ar, 3000, 1, 0.08);
			Out.ar(\out.ir(0), ((tone * 0.5) + air) * a * 0.35);
		}).add;

		// a door on a dry hinge: stick and slip through the wood
		SynthDef(\cockatoo_door, {
			var dur = \x.ir(1.6);
			var t = Line.kr(0, 1, dur, doneAction: 2);
			var rate = (70 + (130 * (t * pi).sin)) * (1 + (LFNoise1.kr(9) * 0.15));
			var slips = Impulse.ar(rate) * LFNoise1.kr(12).range(0.3, 1);
			var body = Klank.ar(`[[310, 740, 1160, 1720, 2600], [1, 0.8, 0.6, 0.4, 0.25], [0.04, 0.03, 0.025, 0.02, 0.015]], slips);
			var env = EnvGen.kr(Env([0, 1, 1, 0], [0.1, (dur - 0.3).max(0.1), 0.2]));
			Out.ar(\out.ir(0), body * env * 0.3);
		}).add;

		s.sync;

		grp = Group.tail(context.xg);
		grpT = Group.head(grp);
		grpS = Group.after(grpT);
		s.sync;
		nxt.fill(0, slots, -1);
		s.sync;
		core = Synth.after(grpS, \cockatoo_core, [\frames, frames, \store, frames / sr, \slotframes, frames / slots,
			\mem, mem, \echo, echo, \imap, imap, \occ, occ, \nxt, nxt,
			\tin, teachBus, \cin, ctlBus, \vout, voiceBus]);
		mix = Synth.after(core, \cockatoo_mix, [\tin, teachBus, \vin, voiceBus, \out, context.out_b]);
		s.sync;

		polls = [\in_amp, \voice_amp, \head, \echo, \in_floor].collect({ arg name; this.addPoll(name, periodic: false) });
		osc = OSCFunc({ arg msg;
			polls.size.do({ arg i; polls[i].update(msg[3 + i]) });
		}, '/cockatoo/state');

		this.addCommand("lesson", "f", { arg msg;
			core.set(\jumpto, (msg[1] * sr).round.clip(0, frames - 1), \t_jump, 1, \teach, 1);
		});
		this.addCommand("teach", "i", { arg msg; core.set(\teach, msg[1].clip(0, 1)) });
		this.addCommand("along", "f", { arg msg; core.set(\along, msg[1]) });
		this.addCommand("mic", "i", { arg msg; core.set(\mic, msg[1].clip(0, 1)) });
		this.addCommand("micgain", "f", { arg msg; core.set(\micgain, msg[1]) });
		this.addCommand("match", "ff", { arg msg; core.set(\mlen, msg[1], \rand, msg[2]) });
		this.addCommand("weights", "ffff", { arg msg;
			core.set(\zcrw, msg[1], \lmsw, msg[2], \scw, msg[3], \stw, msg[4]);
		});

		this.addCommand("say", "iffffff", { arg msg;
			var b = (msg[1] == 1).if({ echo }, { mem });
			Synth.tail(grpS, \cockatoo_say, [\buf, b, \pos, msg[2], \span, msg[3], \tempo, msg[4],
				\amp, msg[5], \wob, msg[6], \transpose, msg[7], \out, ctlBus]);
		});
		this.addCommand("focus", "ff", { arg msg; core.set(\ffrom, msg[1], \flen, msg[2]) });
		this.addCommand("occ", "s", { arg msg;
			var str = msg[1].asString;
			var o = Array.fill(slots, { arg i; (str[i] == $1).if(1, 0) });
			var n = Array.newClear(slots), cur = -1;
			((2 * slots) - 1, (2 * slots) - 2 .. 0).do({ arg j;
				var i = j % slots;
				if (o[i] == 1) { cur = i };
				n[i] = cur;
			});
			occ.setn(0, o);
			nxt.setn(0, n.collect({ arg c; (c < 0).if(-1, { (c * frames / slots).round }) }));
		});
		this.addCommand("hush", "", { grpS.set(\gate, 0) });

		this.addCommand("erase", "ff", { arg msg;
			var a = (msg[1] * sr).round.asInteger % frames;
			var n = (msg[2] * sr).round.asInteger.clip(0, frames);
			var first = n.min(frames - a);
			mem.fill(a, first, 0);
			if (n > first) { mem.fill(0, n - first, 0) };
		});
		this.addCommand("forget", "", { mem.zero });
		this.addCommand("keep", "s", { arg msg; mem.write(msg[1].asString, "wav", "int16") });
		this.addCommand("recall", "s", { arg msg; mem.read(msg[1].asString, 0, frames, 0) });

		this.addCommand("whistle", "ffff", { arg msg;
			if (whistler.isNil) {
				whistler = Synth.head(grpT, \cockatoo_whistle, [\out, teachBus, \freq, msg[1], \amp, msg[2],
					\glide, msg[3], \vib, msg[4]]);
			} {
				whistler.set(\freq, msg[1], \amp, msg[2], \glide, msg[3], \vib, msg[4]);
			};
		});
		this.addCommand("whistle_end", "", {
			if (whistler.notNil) { whistler.set(\gate, 0); whistler = nil };
		});
		this.addCommand("piano", "fff", { arg msg;
			Synth.head(grpT, \cockatoo_piano, [\out, teachBus, \freq, msg[1], \vel, msg[2], \dur, msg[3]]);
		});
		this.addCommand("drum", "if", { arg msg;
			var b = kit[(msg[1].asInteger - 1).clip(0, kit.size - 1)];
			Synth.head(grpT, \cockatoo_drum, [\out, teachBus, \buf, b, \amp, msg[2] * 0.42]);
		});
		this.addCommand("house", "if", { arg msg;
			var def = [\cockatoo_phone, \cockatoo_doorbell, \cockatoo_beep, \cockatoo_kettle, \cockatoo_door][(msg[1].asInteger - 1).clip(0, 4)];
			Synth.head(grpT, def, [\out, teachBus, \x, msg[2]]);
		});

		this.addCommand("beak", "f", { arg msg; mix.set(\beak, msg[1]) });
		this.addCommand("pitch", "f", { arg msg; mix.set(\pitch, msg[1]) });
		this.addCommand("teacher_level", "f", { arg msg; mix.set(\tamp, msg[1]) });
		this.addCommand("cockatoo_level", "f", { arg msg; mix.set(\vamp, msg[1]) });
		this.addCommand("room", "f", { arg msg; mix.set(\room, msg[1]) });
		this.addCommand("level", "f", { arg msg; mix.set(\level, msg[1]) });
	}

	free {
		if (osc.notNil) { osc.free; osc = nil };
		if (grp.notNil) { grp.free; grp = nil };
		[teachBus, ctlBus, voiceBus].do({ arg b; if (b.notNil) { b.free } });
		if (mem.notNil) { mem.free; mem = nil };
		[imap, occ, nxt].do({ arg b; if (b.notNil) { b.free } });
		if (echo.notNil) { echo.free; echo = nil };
		if (kit.notNil) { kit.do({ arg b; b.free }); kit = nil };
	}
}
