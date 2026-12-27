#!/usr/bin/env python3
import json
import sys
from pathlib import Path
import numpy as np
import sherpa_onnx


def measure_f0(samples_arr, sr: int):
    x = np.asarray(samples_arr, dtype=np.float64)
    if x.size < int(sr * 0.5) or not np.all(np.isfinite(x)):
        return None
    x = x - np.mean(x)
    rms_all = float(np.sqrt(np.mean(x * x)))
    if rms_all < 0.01:
        return None
    frame_len = int(sr * 0.04)
    hop = int(sr * 0.02)
    min_lag = max(1, int(sr / 350.0))
    max_lag = min(frame_len - 2, int(sr / 78.0))
    window = np.hanning(frame_len)
    n_fft = 1 << (frame_len * 2 - 1).bit_length()
    f0s = []
    for start in range(0, x.size - frame_len, hop):
        fr = x[start:start + frame_len]
        if float(np.sqrt(np.mean(fr * fr))) < rms_all * 0.35:
            continue
        fr_w = (fr - np.mean(fr)) * window
        spec = np.fft.rfft(fr_w, n=n_fft)
        ac = np.fft.irfft(spec * np.conj(spec), n=n_fft)[:frame_len]
        if ac[0] <= 1e-12:
            continue
        seg = (ac / ac[0])[min_lag:max_lag + 1]
        if seg.size == 0:
            continue
        bi = int(np.argmax(seg))
        if float(seg[bi]) >= 0.45:
            f0s.append(float(sr) / float(min_lag + bi))
    if len(f0s) < 6:
        return None
    return float(np.median(f0s))


def main():
    model_dir = Path(sys.argv[1])
    entry = json.loads(sys.argv[2])

    lexicon_paths = ",".join(
        str(model_dir / f.strip()) for f in entry["lexiconFiles"].split(",") if f.strip()
    )
    fst_paths = ",".join(
        str(model_dir / f.strip()) for f in entry["ruleFsts"].split(",") if f.strip()
    )
    vits_kwargs = {
        "model": str(model_dir / entry["modelFile"]),
        "tokens": str(model_dir / entry["tokensFile"]),
        "noise_scale": 0.50,
        "noise_scale_w": 0.65,
    }
    if lexicon_paths:
        vits_kwargs["lexicon"] = lexicon_paths
    if entry.get("dictDir"):
        vits_kwargs["dict_dir"] = str(model_dir / entry["dictDir"])
    if entry.get("dataDir"):
        vits_kwargs["data_dir"] = str(model_dir / entry["dataDir"])

    tts_cfg = sherpa_onnx.OfflineTtsConfig(
        model=sherpa_onnx.OfflineTtsModelConfig(
            vits=sherpa_onnx.OfflineTtsVitsModelConfig(**vits_kwargs),
            provider="cpu",
            num_threads=4,
        ),
        rule_fsts=fst_paths,
        max_num_sentences=1,
    )
    if not tts_cfg.validate():
        print("[]")
        return

    tts = sherpa_onnx.OfflineTts(tts_cfg)
    num_spk = int(tts.num_speakers)
    if num_spk <= 1:
        print("[]")
        return

    sample_text = "白日依山尽，黄河入海流。欲穷千里目，更上一层楼。"
    profiles = []
    for sid in range(num_spk):
        audio = tts.generate(sample_text, sid=sid, speed=1.0)
        f0 = measure_f0(audio.samples, int(audio.sample_rate))
        if f0 is None:
            profiles.append({"sid": sid, "gender": "N", "f0": 0.0, "style": "标准普通话"})
            continue
        if f0 <= 165.0:
            gender, style = "M", "标准普通话"
        elif f0 >= 180.0:
            gender, style = "F", "标准普通话"
        else:
            gender, style = "N", "标准普通话"
        profiles.append({"sid": sid, "gender": gender, "f0": round(f0, 1), "style": style})

    print(json.dumps(profiles, ensure_ascii=False))


if __name__ == "__main__":
    main()
