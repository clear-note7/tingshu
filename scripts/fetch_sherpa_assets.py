#!/usr/bin/env python3
"""
Download Sherpa-ONNX Android AAR and DUAL top-tier full-precision (non-INT8) offline Chinese neural TTS models
during GitHub Actions build:
  1. Primary (Default, ultra-fast studio broadcast): matcha-icefall-zh-baker + vocos-22khz-univ.onnx (22kHz)
  2. Secondary (187-speaker FP32 Chinese multi-role): vits-zh-hf-fanchen-C (fallback: vits-melo-tts-zh_en)
"""
import json
import os
import re
import shutil
import subprocess
import tarfile
import urllib.request
import zipfile
from pathlib import Path

TOKEN = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or ""
HEADERS = {
    "Accept": "application/vnd.github+json",
    "User-Agent": "VoxPage-ShengZhi-Builder/2.0",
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

        tmp_jar = Path("/tmp/sherpa_classes.jar")
        tmp_jar.write_bytes(zf.read("classes.jar"))
        for cls in [
            "com.k2fsa.sherpa.onnx.OfflineTts",
            "com.k2fsa.sherpa.onnx.OfflineTtsConfig",
            "com.k2fsa.sherpa.onnx.OfflineTtsModelConfig",
            "com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig",
            "com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig",
            "com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig",
            "com.k2fsa.sherpa.onnx.GeneratedAudio",
        ]:
            res = subprocess.run(["javap", "-cp", str(tmp_jar), cls], capture_output=True, text=True)
            if res.returncode == 0:
                print(f"--- {cls} ---")
                print(res.stdout.strip())
        tmp_jar.unlink(missing_ok=True)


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

    # Prune empty directories
    for d in sorted(dst_dir.rglob("*"), reverse=True):
        if d.is_dir() and not any(d.iterdir()):
            d.rmdir()


def build_manifest_entry(model_dir: Path, subdir: str, model_type: str, model_id: str, display_name: str, vocoder_file: str = "") -> dict:
    onnx_files = sorted(p for p in model_dir.glob("*.onnx") if p.name != vocoder_file)
    if not onnx_files:
        raise RuntimeError(f"No acoustic .onnx file found in {model_dir}")
    # Prefer FP32 full precision model over int8 for studio-grade tone accuracy!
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
    }


def fetch_dual_neural_models(assets_root: Path):
    rel = http_get_json("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/tts-models")
    assets_by_name = {a["name"]: a for a in rel.get("assets", [])}
    print(f"Found {len(assets_by_name)} assets in k2-fsa/sherpa-onnx tts-models release.")

    if assets_root.exists():
        shutil.rmtree(assets_root)
    assets_root.mkdir(parents=True, exist_ok=True)

    models_manifest = []

    # ---- Model 1 (Primary Default): Matcha-TTS Baker + Vocos 22kHz Neural Vocoder ----
    # Studio-grade Mandarin broadcast voice, ultra-accurate 4-tones, ~0.10 RTF instant startup!
    matcha_archive = "matcha-icefall-zh-baker.tar.bz2"
    vocoder_candidates = ["vocos-22khz-univ.onnx", "hifigan_v2.onnx", "hifigan_v3.onnx"]
    vocoder_name = next((v for v in vocoder_candidates if v in assets_by_name), None)

    if matcha_archive in assets_by_name and vocoder_name:
        sub = "matcha_baker"
        dst = assets_root / sub
        arc = Path("/tmp") / matcha_archive
        download_file(assets_by_name[matcha_archive]["browser_download_url"], arc)
        extract_tar_bz2(arc, dst)
        download_file(assets_by_name[vocoder_name]["browser_download_url"], dst / vocoder_name)
        entry = build_manifest_entry(
            model_dir=dst,
            subdir=sub,
            model_type="matcha",
            model_id="matcha-icefall-zh-baker",
            display_name="顶级播音 · Matcha+Vocos 22kHz (秒开精准)",
            vocoder_file=vocoder_name,
        )
        models_manifest.append(entry)
        print("Bundled Primary Model:", json.dumps(entry, ensure_ascii=False))
    else:
        print(f"Warning: Matcha Baker ({matcha_archive}) or Vocos ({vocoder_name}) unavailable, skipping slot 1.")

    # ---- Model 2 (Secondary Multi-Role FP32): VITS Fanchen-C (187 Chinese speakers, FP32, full heteronym FST) ----
    secondary_candidates = [
        ("vits-zh-hf-fanchen-C.tar.bz2", "vits", "vits-zh-hf-fanchen-C", "全精度多角色 · 凡尘 187音色 (男女情感)"),
        ("vits-melo-tts-zh_en.tar.bz2", "vits", "vits-melo-tts-zh_en", "顶级 44kHz · MeloTTS 高清播音 (中英)"),
        ("sherpa-onnx-vits-zh-ll.tar.bz2", "vits", "sherpa-onnx-vits-zh-ll", "全精度中文 · VITS-LL 多音色 (纯离线)"),
        ("vits-zh-ll.tar.bz2", "vits", "vits-zh-ll", "全精度中文 · VITS-LL 多音色 (纯离线)"),
    ]
    for filename, mtype, mid, dname in secondary_candidates:
        if filename in assets_by_name:
            sub = "multi_fp32"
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
            models_manifest.append(entry)
            print("Bundled Secondary Model:", json.dumps(entry, ensure_ascii=False))
            break

    if not models_manifest:
        raise RuntimeError("Failed to download any flagship offline Chinese TTS model!")

    catalog = {
        "version": 2,
        "defaultModelId": models_manifest[0]["modelId"],
        "models": models_manifest,
    }
    (assets_root / "models_catalog.json").write_text(
        json.dumps(catalog, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    total_bytes = sum(p.stat().st_size for p in assets_root.rglob("*") if p.is_file())
    print(f"Total bundled neural assets: {total_bytes / (1024 * 1024):.2f} MB across {len(models_manifest)} models.")


def main():
    repo_root = Path.cwd()
    fetch_sherpa_aar(repo_root / "app/libs")
    fetch_dual_neural_models(repo_root / "app/src/main/assets/sherpa_tts_model")


if __name__ == "__main__":
    main()
