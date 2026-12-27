#!/usr/bin/env python3
"""
Download Sherpa-ONNX Android AAR and open-source Chinese multi-speaker neural TTS model
during GitHub Actions build, bundling them directly into the offline APK.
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
    "User-Agent": "VoxPage-ShengZhi-Builder/1.0",
}
if TOKEN:
    HEADERS["Authorization"] = f"Bearer {TOKEN}"


def http_get_json(url: str):
    req = urllib.request.Request(url, headers=HEADERS)
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))


def http_get_text(url: str):
    req = urllib.request.Request(url, headers={"User-Agent": "VoxPage-ShengZhi-Builder/1.0"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read().decode("utf-8", errors="replace")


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
        # Prefer standard android AAR (sherpa-onnx-<ver>.aar, excluding debug/16k special variants if standard exists)
        candidates = [
            a for a in assets
            if a["name"].endswith(".aar")
            and "sherpa-onnx" in a["name"].lower()
            and "debug" not in a["name"].lower()
        ]
        if not candidates:
            continue
        # Sort so standard sherpa-onnx-X.Y.Z.aar comes before specialized variants
        candidates.sort(key=lambda a: (len(a["name"]), a["name"]))
        chosen_asset = candidates[0]
        chosen_tag = rel.get("tag_name")
        break

    if not chosen_asset:
        raise RuntimeError("Could not find sherpa-onnx Android AAR in k2-fsa/sherpa-onnx releases!")

    print(f"Selected Sherpa-ONNX AAR from {chosen_tag}: {chosen_asset['name']}")
    download_file(chosen_asset["browser_download_url"], aar_dest)

    # Verify AAR contents and inspect OfflineTts JVM signature
    with zipfile.ZipFile(aar_dest, "r") as zf:
        names = zf.namelist()
        if "classes.jar" not in names:
            raise RuntimeError("Downloaded AAR is missing classes.jar!")
        so_files = [n for n in names if n.endswith("libsherpa-onnx-jni.so")]
        print("JNI libraries inside AAR:", so_files)
        if not so_files:
            raise RuntimeError("Downloaded AAR is missing libsherpa-onnx-jni.so!")

        # Extract classes.jar temporarily to verify OfflineTts signatures with javap
        tmp_jar = Path("/tmp/sherpa_classes.jar")
        tmp_jar.write_bytes(zf.read("classes.jar"))
        for cls in [
            "com.k2fsa.sherpa.onnx.OfflineTts",
            "com.k2fsa.sherpa.onnx.OfflineTtsConfig",
            "com.k2fsa.sherpa.onnx.OfflineTtsModelConfig",
            "com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig",
            "com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig",
            "com.k2fsa.sherpa.onnx.GeneratedAudio",
        ]:
            res = subprocess.run(
                ["javap", "-cp", str(tmp_jar), cls],
                capture_output=True, text=True
            )
            if res.returncode == 0:
                print(f"--- {cls} ---")
                print(res.stdout.strip())
        tmp_jar.unlink(missing_ok=True)


def fetch_kokoro_speakers(model_id: str) -> list:
    """Try fetching the exact ordered speaker ID list from k2-fsa/sherpa-onnx repo."""
    urls = []
    if "v1_1" in model_id:
        urls = [
            "https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/scripts/kokoro/v1.1-zh/generate_voices_bin.py",
            "https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/scripts/kokoro/v1.1-zh/add_meta_data.py",
        ]
    elif "v1_0" in model_id:
        urls = [
            "https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/scripts/kokoro/v1.0/generate_voices_bin.py",
        ]

    for url in urls:
        try:
            src = http_get_text(url)
            found = re.findall(
                r'["\']((?:af|am|bf|bm|zf|zm|jf|jm|ef|em|ff|hf|hm|if|im|pf|pm)_[a-z0-9_]+)["\']',
                src,
            )
            # Deduplicate preserving exact order
            seen = set()
            ordered = []
            for item in found:
                if item not in seen:
                    seen.add(item)
                    ordered.append(item)
            if len(ordered) >= 20:
                print(f"Fetched {len(ordered)} exact speaker names from {url}")
                return ordered
        except Exception as exc:
            print(f"Note: could not fetch speaker script {url}: {exc}")
    return []


def fetch_neural_model(assets_model_dir: Path):
    rel = http_get_json("https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/tts-models")
    assets_by_name = {a["name"]: a for a in rel.get("assets", [])}

    # Priority order: Studio-grade emotional Chinese multi-speaker neural models (24kHz Kokoro v1.1-zh int8 first!)
    # Includes full jieba dict/, lexicon-zh.txt, and phone/date/number FSTs for accurate Chinese pronunciation.
    preferred = [
        ("kokoro-int8-multi-lang-v1_1.tar.bz2", "kokoro", "kokoro-int8-multi-lang-v1_1"),
        ("kokoro-int8-multi-lang-v1_0.tar.bz2", "kokoro", "kokoro-int8-multi-lang-v1_0"),
        ("vits-melo-tts-zh_en.tar.bz2", "vits", "vits-melo-tts-zh_en"),
        ("sherpa-onnx-vits-zh-ll.tar.bz2", "vits", "sherpa-onnx-vits-zh-ll"),
        ("vits-zh-ll.tar.bz2", "vits", "vits-zh-ll"),
    ]

    chosen = None
    for filename, mtype, mid in preferred:
        if filename in assets_by_name:
            chosen = (assets_by_name[filename], mtype, mid)
            break

    if not chosen:
        raise RuntimeError("No supported Chinese TTS model archive found in tts-models release!")

    asset, model_type, model_id = chosen
    print(f"Selected open-source neural TTS model: {asset['name']} (type={model_type})")

    archive_path = Path("/tmp") / asset["name"]
    download_file(asset["browser_download_url"], archive_path)

    if assets_model_dir.exists():
        shutil.rmtree(assets_model_dir)
    assets_model_dir.mkdir(parents=True, exist_ok=True)

    extract_tmp = Path("/tmp/sherpa_model_extract")
    if extract_tmp.exists():
        shutil.rmtree(extract_tmp)
    extract_tmp.mkdir(parents=True, exist_ok=True)

    print("Extracting model archive...")
    with tarfile.open(archive_path, "r:bz2") as tf:
        tf.extractall(extract_tmp)
    archive_path.unlink(missing_ok=True)

    # Flatten single top-level directory inside tarball
    entries = list(extract_tmp.iterdir())
    src_root = entries[0] if len(entries) == 1 and entries[0].is_dir() else extract_tmp

    # Copy needed runtime files into app/src/main/assets/sherpa_tts_model/
    skip_names = {"test_wavs", ".git", "__pycache__", "LICENSE", "README.md", "README"}
    for item in src_root.iterdir():
        if item.name in skip_names or item.suffix.lower() in (".wav", ".mp3", ".py", ".sh"):
            continue
        dst = assets_model_dir / item.name
        if item.is_dir():
            shutil.copytree(item, dst)
        else:
            shutil.copy2(item, dst)

    shutil.rmtree(extract_tmp, ignore_errors=True)

    # Discover exact model runtime files
    onnx_files = sorted(assets_model_dir.glob("*.onnx"))
    if not onnx_files:
        raise RuntimeError("No .onnx file found inside extracted model!")
    # Prefer int8.onnx if multiple exist
    int8_onnx = [p for p in onnx_files if "int8" in p.name]
    model_file = (int8_onnx[0] if int8_onnx else onnx_files[0]).name

    voices_file = "voices.bin" if (assets_model_dir / "voices.bin").exists() else ""
    tokens_file = "tokens.txt" if (assets_model_dir / "tokens.txt").exists() else ""
    data_dir = "espeak-ng-data" if (assets_model_dir / "espeak-ng-data").is_dir() else ""
    dict_dir = "dict" if (assets_model_dir / "dict").is_dir() else ""

    lexicon_candidates = sorted(assets_model_dir.glob("lexicon*.txt"))
    lexicon_files = ",".join(p.name for p in lexicon_candidates)

    fst_candidates = sorted(assets_model_dir.glob("*.fst"))
    # Prefer phone-zh.fst, date-zh.fst, number-zh.fst, new_heteronym.fst order when present
    fst_priority = {
        "phone-zh.fst": 0, "date-zh.fst": 1, "number-zh.fst": 2, "new_heteronym.fst": 3,
        "phone.fst": 0, "date.fst": 1, "number.fst": 2,
    }
    fst_candidates.sort(key=lambda p: (fst_priority.get(p.name, 99), p.name))
    rule_fsts = ",".join(p.name for p in fst_candidates)
    far_candidates = sorted(assets_model_dir.glob("*.far"))
    rule_fars = ",".join(p.name for p in far_candidates)

    # Prune any empty directories inside assets/sherpa_tts_model
    for d in sorted(assets_model_dir.rglob("*"), reverse=True):
        if d.is_dir() and not any(d.iterdir()):
            d.rmdir()

    speakers = []
    if model_type == "kokoro":
        # 1) Try reading comma-separated speaker_names directly from ONNX model protobuf metadata
        try:
            onnx_bytes = (assets_model_dir / model_file).read_bytes()
            tail = onnx_bytes[-262144:].decode("latin1", errors="ignore")
            m_meta = re.search(r"((?:(?:af|am|bf|bm|zf|zm|jf|jm|ef|em|ff|hf|hm|if|im|pf|pm)_[a-z0-9_]+,){20,}(?:af|am|bf|bm|zf|zm|jf|jm|ef|em|ff|hf|hm|if|im|pf|pm)_[a-z0-9_]+)", tail)
            if m_meta:
                speakers = m_meta.group(1).split(",")
                print(f"Extracted {len(speakers)} exact speaker names from ONNX metadata!")
        except Exception as exc:
            print(f"Note: ONNX metadata scan skipped: {exc}")
        # 2) Fallback to fetching official speaker script from k2-fsa/sherpa-onnx
        if not speakers:
            speakers = fetch_kokoro_speakers(model_id)

    manifest = {
        "modelType": model_type,
        "modelId": model_id,
        "displayName": (
            "内置高音质情感播音 · Kokoro v1.1 真人多音色 (纯离线)"
            if "v1_1" in model_id
            else (
                "内置高音质情感播音 · Kokoro v1.0 真人多音色 (纯离线)"
                if model_type == "kokoro"
                else (
                    "内置高清 44kHz · MeloTTS 播音女声 (纯离线)"
                    if "melo" in model_id
                    else f"内置情感神经网络 · {model_id} (纯离线)"
                )
            )
        ),
        "modelFile": model_file,
        "voicesFile": voices_file,
        "tokensFile": tokens_file,
        "lexiconFiles": lexicon_files,
        "dataDir": data_dir,
        "dictDir": dict_dir,
        "ruleFsts": rule_fsts,
        "ruleFars": rule_fars,
        "speakers": speakers,
    }
    (assets_model_dir / "model_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    total_bytes = sum(p.stat().st_size for p in assets_model_dir.rglob("*") if p.is_file())
    print(f"Prepared model assets ({total_bytes / (1024 * 1024):.2f} MB): {json.dumps({k: v for k, v in manifest.items() if k != 'speakers'}, ensure_ascii=False)}")
    print(f"Speaker metadata count: {len(speakers)}")


def main():
    repo_root = Path.cwd()
    fetch_sherpa_aar(repo_root / "app/libs")
    fetch_neural_model(repo_root / "app/src/main/assets/sherpa_tts_model")


if __name__ == "__main__":
    main()
