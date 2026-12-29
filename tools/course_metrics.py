"""统计课程提交的自编业务源码。运行环境 Python 3.11+，Pygments 2.21。"""
import ast
import re
from pathlib import Path

from pygments import lex
from pygments.lexers import get_lexer_by_name
from pygments.token import Comment

BASE = Path(__file__).resolve().parents[1]


def count(path, language):
    """按物理行计数，保留与注释同行的代码，排除独立注解和说明字符串。"""
    source = path.read_text(encoding="utf-8-sig")
    ignored = set()
    if language == "python":
        for item in ast.walk(ast.parse(source)):
            if isinstance(item, ast.Expr) and isinstance(item.value, ast.Constant) and isinstance(item.value.value, str):
                ignored.update(range(item.lineno, item.end_lineno + 1))
    if path.suffix == ".vue":
        source = re.sub(r"<!--.*?-->", lambda m: "\n" * m[0].count("\n"), source, flags=re.S)
    lexer = get_lexer_by_name(language, stripnl=False, ensurenl=False)
    clean = "".join("\n" * token.count("\n") if kind in Comment else token
                    for kind, token in lex(source, lexer))
    return sum(1 for n, line in enumerate(clean.splitlines(), 1)
               if n not in ignored and line.strip() and not (
                   language == "kotlin" and re.fullmatch(r"@[\w.:]+(?:\(.*\))?", line.strip())
               ))


def main():
    groups = {
        "Android": [(p, "kotlin") for p in (BASE / "app/src/main/java").rglob("*.kt")],
        "Web": [(p, {".ts": "typescript", ".vue": "vue", ".css": "css"}[p.suffix])
                for p in (BASE / "web/src").rglob("*") if p.suffix in {".vue", ".css", ".ts"}],
        "API": [(BASE / "backend" / name, "python") for name in ("ledger.py", "panel.py", "manage.py")],
    }
    for component, files in groups.items():
        print(component, "files", len(files), "lines", sum(count(p, lang) for p, lang in files))


if __name__ == "__main__":
    main()
