#!/bin/sh
# E-08 收口归档：一条命令完成「打最终 commit 快照 + SHA256 + 解包验证」。
#
# 为什么要有这个脚本：S6-04 的归档是手工敲的四条命令（git archive / shasum / 解包 / mvn verify），
# 记录里写得清楚，但下一次交接前没人能保证还照那个顺序做——手工步骤会漂，
# 尤其是「解包验证」这一步最容易被省掉：包看着有 1.1 MB，里面少了哪个目录没人知道。
#
# 用法：
#   sh scripts/deploy/final_archive.sh              # 归档 HEAD，解包后编译验证
#   sh scripts/deploy/final_archive.sh --full       # 解包后跑完整 verify（含真库 IT，自建临时库，慢）
#   sh scripts/deploy/final_archive.sh --out DIR    # 换输出目录（默认 <仓库>/交付归档）
#   sh scripts/deploy/final_archive.sh --keep       # 保留解包目录，便于人工翻看
#
# 退出码 = 失败条数。工作树不干净一律拒绝：包和 HEAD 不一致的归档等于没有归档。
set -u

MODE="quick"
OUT=""
KEEP=0
while [ $# -gt 0 ]; do
    case "$1" in
        --full) MODE="full" ;;
        --out) shift; OUT="${1:-}" ;;
        --keep) KEEP=1 ;;
        -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
        *) echo "未知参数：$1" >&2; exit 2 ;;
    esac
    shift
done

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
GIT_ROOT="$(git -C "$SCRIPT_DIR" rev-parse --show-toplevel 2>/dev/null)" || {
    echo "FAIL 这里不在 git 仓库里：$SCRIPT_DIR" >&2; exit 1; }
[ -n "$OUT" ] || OUT="$GIT_ROOT/交付归档"

FAIL=0
say() { printf '%s\n' "$*"; }
pass() { say "PASS | $*"; }
fail() { say "FAIL | $*"; FAIL=$((FAIL + 1)); }
skip() { say "SKIP | $*"; }

# ---- 0. 前置：工作树必须干净 ----
DIRTY="$(git -C "$GIT_ROOT" -c core.quotepath=false status --porcelain --untracked-files=normal)"
if [ -n "$DIRTY" ]; then
    fail "工作树不干净，拒绝归档（已提交内容才进包）"
    say "$DIRTY" | head -10 | sed 's/^/       /'
    say "SUMMARY: 1 失败 / 0 通过（先提交或 stash）"
    exit "$FAIL"
fi
pass "工作树干净"

# ---- 1. 快照身份 ----
SHA="$(git -C "$GIT_ROOT" rev-parse HEAD)"
SHORT="$(printf '%s' "$SHA" | cut -c1-7)"
SUBJECT="$(git -C "$GIT_ROOT" log -1 --pretty=%s)"
TRACKED="$(git -C "$GIT_ROOT" ls-tree -r HEAD --name-only | wc -l | tr -d ' ')"
say "      HEAD $SHORT  $SUBJECT"
say "      跟踪文件 $TRACKED 个"

mkdir -p "$OUT" || { fail "建不出输出目录：$OUT"; exit "$FAIL"; }
TAR="$OUT/cutplan-$SHORT-src.tar.gz"
ZIP="$OUT/cutplan-$SHORT-src.zip"

# ---- 2. 打包（tar.gz 首选：macOS unzip 对中文目录会 Illegal byte sequence） ----
if git -C "$GIT_ROOT" archive --format=tar.gz --prefix="cutplan-$SHORT/" -o "$TAR" "$SHA"; then
    pass "tar.gz 已生成 $(basename "$TAR") ($(du -h "$TAR" | cut -f1))"
else
    fail "tar.gz 生成失败"; exit "$FAIL"
fi
if git -C "$GIT_ROOT" archive --format=zip --prefix="cutplan-$SHORT/" -o "$ZIP" "$SHA"; then
    pass "zip 备选已生成 $(basename "$ZIP")"
else
    fail "zip 生成失败"
fi

# ---- 3. SHA256 台账（同版本重打只留一行） ----
TAR_SUM="$(shasum -a 256 "$TAR" | cut -d' ' -f1)"
ZIP_SUM="$(shasum -a 256 "$ZIP" | cut -d' ' -f1)"
SUMS="$OUT/SHA256SUMS"
TMP_SUMS="$SUMS.tmp.$$"
[ -f "$SUMS" ] && grep -v "cutplan-$SHORT-src\.\(tar\.gz\|zip\)$" "$SUMS" > "$TMP_SUMS" || : > "$TMP_SUMS"printf '%s  %s\n' "$TAR_SUM" "$(basename "$TAR")" >> "$TMP_SUMS"
printf '%s  %s\n' "$ZIP_SUM" "$(basename "$ZIP")" >> "$TMP_SUMS"
mv "$TMP_SUMS" "$SUMS"
pass "SHA256 已登记：$(basename "$TAR") $TAR_SUM"

# ---- 4. 清单：交接时不需要人再解释这个包是什么 ----
MANIFEST="$OUT/MANIFEST-$SHORT.txt"
{
    echo "归档清单"
    echo "  commit      $SHA"
    echo "  commit 说明 $SUBJECT"
    echo "  打包时间    $(date '+%Y-%m-%d %H:%M:%S %Z')"
    echo "  跟踪文件    $TRACKED 个"
    echo "  tar.gz      $(basename "$TAR")  $TAR_SUM"
    echo "  zip         $(basename "$ZIP")  $ZIP_SUM"
    echo "  解包验证    $([ "$MODE" = full ] && echo '完整 verify（含真库 IT）' || echo '编译 + 结构核对')"
    echo "  说明        tar.gz 为首选；macOS 的 unzip 解含中文目录的 zip 会报 Illegal byte sequence，"
    echo "              那是解包工具不认 UTF-8 文件名，不是包坏了（用 ditto -x -k 或 tar.gz）。"
} > "$MANIFEST"
pass "清单已写 $(basename "$MANIFEST")"

# ---- 5. 解包验证：不看一眼解出来的东西，等于没验证 ----
WORK="$(mktemp -d "${TMPDIR:-/tmp}/cutplan-archive-XXXXXX")" || { fail "mktemp 失败"; exit "$FAIL"; }
FULL_DB=""
cleanup() {
    # 临时库必须删：留下一个带 schema 的 cutplan_arch_* 库，下次 IT 会因
    # 「relation plan already exists」集体报错，看起来像代码坏了。
    [ -n "$FULL_DB" ] && dropdb -h 127.0.0.1 --if-exists "$FULL_DB" 2>/dev/null
    [ "$KEEP" = 1 ] || rm -rf "$WORK"
}
trap cleanup EXIT INT TERM

if tar -xzf "$TAR" -C "$WORK"; then
    pass "解包成功 → $WORK/cutplan-$SHORT"
else
    fail "解包失败（tar 报错，包真坏了）"
    exit "$FAIL"
fi

SRC="$WORK/cutplan-$SHORT"
if [ -d "$SRC" ]; then
    pass "顶层目录与 prefix 一致"
else
    fail "解包后找不到 cutplan-$SHORT 目录"
    exit "$FAIL"
fi

# 5a. 文件数必须与 git 跟踪数一致：少了就是 archive 漏了子树（中文目录解包坑的前兆）
GOT="$(find "$SRC" -type f -o -type l | wc -l | tr -d ' ')"
if [ "$GOT" = "$TRACKED" ]; then
    pass "文件数一致（${GOT}）"
else
    fail "文件数不一致：包内 $GOT / HEAD $TRACKED"
fi

# 5b. 关键路径在不在：文件数对得上但目录串位（比如全挤在根下）时，这条能抓住
MISSING=0
for p in "08-源代码/cutplan/pom.xml" "08-源代码/cutplan/cutplan-bootstrap/pom.xml" \
         "08-源代码/cutplan/scripts/deploy/start.sh" "06-详细设计" "07-实施计划" "PROJECT_MEMORY.md"; do
    if [ ! -e "$SRC/$p" ]; then
        fail "包内缺关键路径：$p"
        MISSING=$((MISSING + 1))
    fi
done
[ "$MISSING" = 0 ] && pass "关键路径齐全（含中文目录 06/07，说明包本身没问题）"

# 5c. 构建验证：证明「新环境只靠这个包能编起来」
MVN=""
command -v mvn >/dev/null 2>&1 && MVN="mvn"
if [ -z "$MVN" ]; then
    skip "未找到 mvn，跳过构建验证（包结构与文件数已核）"
else
    if [ -z "${JAVA_HOME:-}" ]; then
        skip "未设置 JAVA_HOME，跳过构建验证"
    else
        LOG="$WORK/build.log"
        if [ "$MODE" = "full" ]; then
            GOAL="verify -DskipITs=false"
            # 真库 IT 自己带 Flyway 迁移，**只能在全新 schema 上跑**：
            # 拿在用的 cutplan_test 跑会集体报「relation plan already exists」，
            # 看起来像代码坏了，实际是库脏了。所以临时建一个用完就删。
            if command -v createdb >/dev/null 2>&1; then
                FULL_DB="cutplan_arch_$(date +%H%M%S)$$"
                if createdb -h 127.0.0.1 "$FULL_DB" 2>/dev/null; then
                    GOAL="$GOAL -Dit.db.url=jdbc:postgresql://127.0.0.1:5432/$FULL_DB"
                    pass "临时库 $FULL_DB 已建（用完即删）"
                else
                    FULL_DB=""
                    skip "建不出临时库，IT 改跑默认 cutplan_test（库不干净会报 schema 已存在）"
                fi
            else
                skip "没有 createdb，IT 改跑默认 cutplan_test"
            fi
            say "      跑完整 verify（含真库 IT），可能要几分钟…"
        else
            GOAL="compile"
        fi
        if ( cd "$SRC/08-源代码/cutplan" && $MVN -o -B -q $GOAL > "$LOG" 2>&1 ); then
            pass "解包后 $GOAL 成功（新环境可构建）"
            # -q 把测试统计吞了，但「验证过」必须有一个数字可查：
            # 从报告 XML 里把总数拉出来，省得交接时只能听一句「跑过了」。
            if [ "$MODE" = "full" ]; then
                STATS="$(find "$SRC/08-源代码/cutplan" -path '*/target/*-reports/TEST-*.xml' -type f -print0 2>/dev/null \
                    | xargs -0 awk 'match($0, /tests="[0-9]+"/) { t += substr($0, RSTART + 7, RLENGTH - 8) }
                                    match($0, /failures="[0-9]+"/) { f += substr($0, RSTART + 10, RLENGTH - 11) }
                                    match($0, /errors="[0-9]+"/) { e += substr($0, RSTART + 8, RLENGTH - 9) }
                                    END { printf "%d %d %d", t, f, e }' 2>/dev/null)"
                T="$(printf '%s' "$STATS" | cut -d' ' -f1)"
                FF="$(printf '%s' "$STATS" | cut -d' ' -f2)"
                EE="$(printf '%s' "$STATS" | cut -d' ' -f3)"
                if [ -n "$T" ] && [ "$FF" = 0 ] && [ "$EE" = 0 ]; then
                    pass "测试全绿：${T} 例，0 失败 0 错误"
                elif [ -n "$T" ]; then
                    fail "测试有红：${T} 例，失败 ${FF}，错误 ${EE}"
                else
                    skip "拉不到测试统计（报告目录不在预期位置）"
                fi
            fi
        else
            fail "解包后 $GOAL 失败，日志尾部："
            tail -15 "$LOG" | sed 's/^/       /'
        fi
    fi
fi

say ""
say "SUMMARY: 失败 $FAIL 条 | 包：$TAR"
say "         SHA256 $TAR_SUM"
[ "$KEEP" = 1 ] && say "         解包目录保留在 $SRC"
exit "$FAIL"
