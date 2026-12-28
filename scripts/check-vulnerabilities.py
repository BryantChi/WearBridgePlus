#!/usr/bin/env python3
"""用 OSV（Google 維護的公開漏洞資料庫）檢查 SBOM 裡每個套件是否有已知漏洞。

用法：
  cd wearos-app && ./gradlew :app:cyclonedxDirectBom
  python3 scripts/check-vulnerabilities.py wearos-app/app/build/reports/cyclonedx-direct/bom.json

只會送出公開套件的名稱與版本，不含專案資訊。發現漏洞時結束碼為 1。
"""
import json
import sys
import urllib.request

OSV = "https://api.osv.dev/v1/"


def fetch(url, body=None):
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(url, data, {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def main(sbom_path):
    with open(sbom_path, encoding="utf-8") as file:
        components = json.load(file).get("components", [])
    purls = sorted({c["purl"].split("?")[0] for c in components if c.get("purl", "").startswith("pkg:maven/")})
    if not purls:
        # 清單是空的代表 SBOM 沒產生好，不能當成「沒有漏洞」
        sys.exit(f"錯誤：{sbom_path} 裡沒有任何 Maven 套件")

    results = fetch(OSV + "querybatch", {"queries": [{"package": {"purl": p}} for p in purls]})["results"]
    found = [(p, v["id"]) for p, r in zip(purls, results, strict=True) for v in r.get("vulns", [])]
    for purl, vuln_id in found:
        detail = fetch(OSV + "vulns/" + vuln_id)
        names = ", ".join([vuln_id, *detail.get("aliases", [])])
        print(f"✗ {purl}\n  {names}：{detail.get('summary', '')}")
    print(f"檢查 {len(purls)} 個套件，發現 {len(found)} 個已知漏洞")
    return 1 if found else 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
