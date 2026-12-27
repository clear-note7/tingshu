#!/usr/bin/env python3
"""
Download Sherpa-ONNX Android AAR and STANDARD PUTONGHUA (标准普通话) full-precision offline Chinese neural TTS models:
  1. Primary (Standard Putonghua Multi-Speaker · 5 clean broadcast voices): sherpa-onnx-vits-zh-ll
  2. Secondary (44.1kHz Standard Mandarin + English): vits-melo-tts-zh_en
Runs F0 gender verification inside an isolated Python venv so Ubuntu 24.04 PEP 668 never fails.
"""
import json
import os
import shutil
import subprocess
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

TOKEN = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or ""
HEADERS = {
    "Accept": "application/vnd.github+json",
    "User-Agent": "VoxPage-ShengZhi-Builder/5.0",
}
if TOKEN:
    HEADERS["Authorization"] = f"Bearer {TOKEN}"


def http_get_json(url: str):
    req = urllib.request.Request(url, headers=HEADERS)
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))


def download_file(url: str, dest: Path):
    dest.parent.mkdir(parents=True, exist_ok=True)
    print(f"Downloading {url} -> {dest}")
    cmd = ["curl", "-fL", "--retry", "4", "--retry-delay", "3", "-o", str(dest), url]
    if TOKEN and "api.github.com" in url:
        cmd.extend(["-H", f"Authorization: Bearer {TOKEN}"])
    subprocess.run(cmd, check=True)
    size_mb = dest.stat().st_size / (1024 * 1024)
    print(f"Downloaded {dest.name}: {size_mb:.2f} MB")


def fetch_sherpa_aar(libs_dir: Path):
    aar_dest = libs_dir / "sherpa-onnx.aar"
    releases = http_get_json("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases?per_page=25")
    chosen_asset = None
    chosen_tag = None

    for rel in releases:
        if rel.get("draft") or rel.get("prerelease"):
            continue
        assets = rel.get("assets", [])
        candidates = [
            a for a in assets
            if a["name"].endswith(".aar")
            and "sherpa-onnx" in a["name"].lower()
            and "debug" not in a["name"].lower()
        ]
        if not candidates:
            continue
        candidates.sort(key=lambda a: (len(a["name"]), a["name"]))
        chosen_asset = candidates[0]
        chosen_tag = rel.get("tag_name")
        break

    if not chosen_asset:
        raise RuntimeError("Could not find sherpa-onnx Android AAR in k2-fsa/sherpa-onnx releases!")

    print(f"Selected Sherpa-ONNX AAR from {chosen_tag}: {chosen_asset['name']}")
    download_file(chosen_asset["browser_download_url"], aar_dest)

    with zipfile.ZipFile(aar_dest, "r") as zf:
        names = zf.namelist()
        if "classes.jar" not in names:
            raise RuntimeError("Downloaded AAR is missing classes.jar!")
        so_files = [n for n in names if n.endswith("libsherpa-onnx-jni.so")]
        print("JNI libraries inside AAR:", so_files)
        if not so_files:
            raise RuntimeError("Downloaded AAR is missing libsherpa-onnx-jni.so!")


def extract_tar_bz2(archive_path: Path, dst_dir: Path):
    if dst_dir.exists():
        shutil.rmtree(dst_dir)
    dst_dir.mkdir(parents=True, exist_ok=True)

    extract_tmp = Path("/tmp/sherpa_model_extract")
    if extract_tmp.exists():
        shutil.rmtree(extract_tmp)
    extract_tmp.mkdir(parents=True, exist_ok=True)

    print(f"Extracting {archive_path.name}...")
    with tarfile.open(archive_path, "r:bz2") as tf:
        tf.extractall(extract_tmp)
    archive_path.unlink(missing_ok=True)

    entries = list(extract_tmp.iterdir())
    src_root = entries[0] if len(entries) == 1 and entries[0].is_dir() else extract_tmp

    skip_names = {"test_wavs", ".git", "__pycache__", "LICENSE", "README.md", "README"}
    for item in src_root.iterdir():
        if item.name in skip_names or item.suffix.lower() in (".wav", ".mp3", ".py", ".sh"):
            continue
        dst = dst_dir / item.name
        if item.is_dir():
            shutil.copytree(item, dst)
        else:
            shutil.copy2(item, dst)

    shutil.rmtree(extract_tmp, ignore_errors=True)

    for d in sorted(dst_dir.rglob("*"), reverse=True):
        if d.is_dir() and not any(d.iterdir()):
            d.rmdir()


def verify_speakers_in_venv(model_dir: Path, entry: dict) -> list:
    venv_dir = Path("/tmp/sherpa_f0_venv")
    py_bin = venv_dir / "bin/python"
    if not py_bin.exists():
        try:
            subprocess.run([sys.executable, "-m", "venv", str(venv_dir)], check=True, timeout=60)
            subprocess.run(
                [str(py_bin), "-m", "pip", "install", "--quiet", "--disable-pip-version-check", "numpy", "sherpa-onnx"],
                check=True,
                timeout=240,
            )
        except Exception as exc:
            print(f"Note: venv setup for F0 analysis skipped ({exc}).")
            return []

    helper_script = Path(__file__).resolve().parent / "analyze_f0_helper.py"
    try:
        res = subprocess.run(
            [str(py_bin), str(helper_script), str(model_dir), json.dumps(entry)],
            check=True,
            capture_output=True,
            text=True,
            timeout=240,
        )
        out_lines = [ln.strip() for ln in res.stdout.splitlines() if ln.strip()]
        profiles = json.loads(out_lines[-1]) if out_lines else []
        print("Verified Standard Putonghua speaker profiles:", json.dumps(profiles, ensure_ascii=False))
        return profiles
    except Exception as exc:
        print(f"Warning: F0 helper failed ({exc}); using clean ID labels.")
        return []


def build_manifest_entry(model_dir: Path, subdir: str, model_type: str, model_id: str, display_name: str, vocoder_file: str = "") -> dict:
    onnx_files = sorted(p for p in model_dir.glob("*.onnx") if p.name != vocoder_file)
    if not onnx_files:
        raise RuntimeError(f"No acoustic .onnx file found in {model_dir}")
    fp32_onnx = [p for p in onnx_files if "int8" not in p.name.lower()]
    model_file = (fp32_onnx[0] if fp32_onnx else onnx_files[0]).name

    voices_file = "voices.bin" if (model_dir / "voices.bin").exists() else ""
    tokens_file = "tokens.txt" if (model_dir / "tokens.txt").exists() else ""
    data_dir = "espeak-ng-data" if (model_dir / "espeak-ng-data").is_dir() else ""
    dict_dir = "dict" if (model_dir / "dict").is_dir() else ""

    lexicon_candidates = sorted(model_dir.glob("lexicon*.txt"))
    lexicon_files = ",".join(p.name for p in lexicon_candidates)

    fst_candidates = sorted(model_dir.glob("*.fst"))
    fst_priority = {
        "phone.fst": 0, "phone-zh.fst": 0,
        "date.fst": 1, "date-zh.fst": 1,
        "number.fst": 2, "number-zh.fst": 2,
        "new_heteronym.fst": 3,
    }
    fst_candidates.sort(key=lambda p: (fst_priority.get(p.name, 99), p.name))
    rule_fsts = ",".join(p.name for p in fst_candidates)
    rule_fars = ",".join(p.name for p in sorted(model_dir.glob("*.far")))

    return {
        "subdir": subdir,
        "modelType": model_type,
        "modelId": model_id,
        "displayName": display_name,
        "modelFile": model_file,
        "vocoderFile": vocoder_file,
        "voicesFile": voices_file,
        "tokensFile": tokens_file,
        "lexiconFiles": lexicon_files,
        "dataDir": data_dir,
        "dictDir": dict_dir,
        "ruleFsts": rule_fsts,
        "ruleFars": rule_fars,
        "speakers": [],
        "speakerProfiles": [],
    }


def fetch_standard_mandarin_models(assets_root: Path):
    rel = http_get_json("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/tts-models")
    assets_by_name = {a["name"]: a for a in rel.get("assets", [])}
    print(f"Found {len(assets_by_name)} assets in k2-fsa/sherpa-onnx tts-models release.")

    if assets_root.exists():
        shutil.rmtree(assets_root)
    assets_root.mkdir(parents=True, exist_ok=True)

    models_manifest = []

    # ---- Model 1 (Standard Putonghua Multi-Speaker · 5 clean broadcast voices): sherpa-onnx-vits-zh-ll ----
    ll_candidates = [
        ("sherpa-onnx-vits-zh-ll.tar.bz2", "vits", "sherpa-onnx-vits-zh-ll", "标准普通话 · 5音色"),
        ("vits-zh-ll.tar.bz2", "vits", "vits-zh-ll", "标准普通话 · 5音色"),
    ]
    for filename, mtype, mid, dname in ll_candidates:
        if filename in assets_by_name:
            sub = "mandarin_ll"
            dst = assets_root / sub
            arc = Path("/tmp") / filename
            download_file(assets_by_name[filename]["browser_download_url"], arc)
            extract_tar_bz2(arc, dst)
            entry = build_manifest_entry(
                model_dir=dst,
                subdir=sub,
                model_type=mtype,
                model_id=mid,
                display_name=dname,
            )
            entry["speakerProfiles"] = verify_speakers_in_venv(dst, entry)
            models_manifest.append(entry)
            print("Bundled Standard Putonghua Multi-Speaker Model:", json.dumps({k: v for k, v in entry.items() if k != "speakerProfiles"}, ensure_ascii=False))
            break

    # ---- Model 2 (44.1kHz Standard Mandarin + English): vits-melo-tts-zh_en ----
    if "vits-melo-tts-zh_en.tar.bz2" in assets_by_name:
        sub = "melo_44k"
        dst = assets_root / sub
        arc = Path("/tmp/vits-melo-tts-zh_en.tar.bz2")
        download_file(assets_by_name["vits-melo-tts-zh_en.tar.bz2"]["browser_download_url"], arc)
        extract_tar_bz2(arc, dst)
        entry = build_manifest_entry(
            model_dir=dst,
            subdir=sub,
            model_type="vits",
            model_id="vits-melo-tts-zh_en",
            display_name="MeloTTS · 44.1kHz 中英",
        )
        models_manifest.append(entry)
        print("Bundled 44.1kHz Model:", json.dumps(entry, ensure_ascii=False))

    if not models_manifest:
        raise RuntimeError("Failed to download any standard Mandarin offline TTS model!")

    catalog = {
        "version": 5,
        "defaultModelId": models_manifest[0]["modelId"],
        "models": models_manifest,
    }
    (assets_root / "models_catalog.json").write_text(
        json.dumps(catalog, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    total_bytes = sum(p.stat().st_size for p in assets_root.rglob("*") if p.is_file())
    print(f"Total bundled neural assets: {total_bytes / (1024 * 1024):.2f} MB across {len(models_manifest)} standard Mandarin models.")




def fetch_offline_asr_model(assets_asr_dir: Path):
    """
    Download and bundle a pure-offline Chinese/multilingual int8 ASR model from k2-fsa/sherpa-onnx
    (prefers SenseVoice int8 with built-in Chinese punctuation & ITN; falls back to Paraformer-zh-small).
    """
    rel = http_get_json("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/asr-models")
    assets = rel.get("assets", [])
    assets_by_name = {a["name"]: a for a in assets}
    print(f"Found {len(assets_by_name)} assets in k2-fsa/sherpa-onnx asr-models release.")

    # Priority 1: Dedicated SenseVoice int8 archive (~155MB, Chinese+English+Cantonese+punct+ITN)
    chosen = None
    explicit_preferred = [
        ("sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2", "sense_voice", "sense-voice-int8-2025"),
        ("sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2", "sense_voice", "sense-voice-int8-2024"),
        ("sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2", "sense_voice", "sense-voice-int8-2024"),
        ("sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2", "paraformer", "paraformer-zh-small"),
        ("sherpa-onnx-paraformer-zh-2024-03-09.tar.bz2", "paraformer", "paraformer-zh-int8"),
    ]
    for fname, mtype, mid in explicit_preferred:
        if fname in assets_by_name:
            chosen = (assets_by_name[fname], mtype, mid)
            break

    # Dynamic match fallback in case release dates updated
    if not chosen:
        sv_int8 = [a for a in assets if "sense-voice" in a["name"] and "int8" in a["name"] and a["name"].endswith(".tar.bz2")]
        sv_any = [a for a in assets if "sense-voice" in a["name"] and "zh" in a["name"] and a["name"].endswith(".tar.bz2")]
        pf_small = [a for a in assets if "paraformer-zh-small" in a["name"] and a["name"].endswith(".tar.bz2")]
        if sv_int8:
            a = sorted(sv_int8, key=lambda x: x["name"], reverse=True)[0]
            chosen = (a, "sense_voice", a["name"].removesuffix(".tar.bz2"))
        elif sv_any:
            a = sorted(sv_any, key=lambda x: x["name"], reverse=True)[0]
            chosen = (a, "sense_voice", a["name"].removesuffix(".tar.bz2"))
        elif pf_small:
            a = sorted(pf_small, key=lambda x: x["name"], reverse=True)[0]
            chosen = (a, "paraformer", a["name"].removesuffix(".tar.bz2"))

    if not chosen:
        raise RuntimeError("No supported Chinese offline ASR model found in k2-fsa/sherpa-onnx asr-models!")

    asset, model_type, model_id = chosen
    print(f"Selected offline ASR model: {asset['name']} (type={model_type})")

    arc = Path("/tmp") / asset["name"]
    download_file(asset["browser_download_url"], arc)

    extract_tmp = Path("/tmp/sherpa_asr_extract")
    if extract_tmp.exists():
        shutil.rmtree(extract_tmp)
    extract_tmp.mkdir(parents=True, exist_ok=True)

    print(f"Extracting {arc.name}...")
    with tarfile.open(arc, "r:bz2") as tf:
        tf.extractall(extract_tmp)
    arc.unlink(missing_ok=True)

    entries = list(extract_tmp.iterdir())
    src_root = entries[0] if len(entries) == 1 and entries[0].is_dir() else extract_tmp

    # Copy ONLY the compact int8 onnx model + tokens.txt (never bundle the 900MB fp32 model.onnx!)
    onnx_files = sorted(src_root.glob("*.onnx"))
    int8_onnx = [p for p in onnx_files if "int8" in p.name.lower()]
    if not onnx_files:
        raise RuntimeError("No .onnx file found inside extracted ASR archive!")
    chosen_onnx = int8_onnx[0] if int8_onnx else onnx_files[0]

    tokens_src = src_root / "tokens.txt"
    if not tokens_src.exists():
        raise RuntimeError("tokens.txt missing inside extracted ASR archive!")

    if assets_asr_dir.exists():
        shutil.rmtree(assets_asr_dir)
    assets_asr_dir.mkdir(parents=True, exist_ok=True)

    shutil.copy2(chosen_onnx, assets_asr_dir / chosen_onnx.name)
    shutil.copy2(tokens_src, assets_asr_dir / "tokens.txt")
    shutil.rmtree(extract_tmp, ignore_errors=True)

    display_name = (
        "SenseVoice 离线语音识别（中英标点）"
        if model_type == "sense_voice"
        else "Paraformer 中文离线语音识别"
    )
    manifest = {
        "modelType": model_type,
        "modelId": model_id,
        "displayName": display_name,
        "modelFile": chosen_onnx.name,
        "tokensFile": "tokens.txt",
    }
    (assets_asr_dir / "asr_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    total_mb = sum(p.stat().st_size for p in assets_asr_dir.rglob("*") if p.is_file()) / (1024 * 1024)
    print(f"Bundled offline ASR model ({total_mb:.2f} MB): {json.dumps(manifest, ensure_ascii=False)}")


def main():
    repo_root = Path.cwd()
    fetch_sherpa_aar(repo_root / "app/libs")
    fetch_standard_mandarin_models(repo_root / "app/src/main/assets/sherpa_tts_model")
    fetch_offline_asr_model(repo_root / "app/src/main/assets/sherpa_asr_model")


if __name__ == "__main__":
    main()
