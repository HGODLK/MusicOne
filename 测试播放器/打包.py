"""把各播放器的“源文件”打成 .mscs，成品放在“播放器”目录。用法：python -I 打包.py [名字片段 ...]，不带参数打包全部。"""
import json, pathlib, sys, zipfile

ROOT = pathlib.Path(__file__).resolve().parent
TEXT = {".json", ".txt"}


def pack(folder: pathlib.Path) -> pathlib.Path:
    source = folder / "源文件"
    manifest = json.loads((source / "manifest.json").read_text("utf-8"))
    used = json.dumps(manifest, ensure_ascii=False)
    for path in manifest["layouts"].values():
        if isinstance(path, dict):
            continue
        used += json.dumps(json.loads((source / path).read_text("utf-8")), ensure_ascii=False)
    target = ROOT / "播放器" / f"{manifest['name']}.mscs"
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for file in sorted(source.rglob("*")):
            if not file.is_file():
                continue
            name = file.relative_to(source).as_posix()
            if name.startswith("assets/") and name not in used:
                print(f"  没有用到，未打包：{name}")
                continue
            data = file.read_bytes()
            if file.suffix in TEXT and file.suffix == ".json":
                data = json.dumps(json.loads(data), ensure_ascii=False, separators=(",", ":")).encode()
            info = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)
    return target


if __name__ == "__main__":
    for item in sorted(ROOT.iterdir()):
        if (item / "源文件" / "manifest.json").exists() and (not sys.argv[1:] or any(a in item.name for a in sys.argv[1:])):
            out = pack(item)
            print(f"{out.name}  {out.stat().st_size / 1024:.0f} KB")
