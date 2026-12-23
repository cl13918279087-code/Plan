// MD -> DOCX 转换（本项目使用手册专用，通用性够用即可）
const fs = require("fs");
const path = require("path");
const {
  Document, Packer, Paragraph, TextRun, Table, TableRow, TableCell,
  Header, Footer, AlignmentType, LevelFormat, HeadingLevel, BorderStyle,
  WidthType, ShadingType, VerticalAlign, PageNumber, PageBreak,
} = require("docx");

const [, , inFile, outFile] = process.argv;
const md = fs.readFileSync(inFile, "utf8").replace(/\r\n/g, "\n");

const USABLE = 9026; // A4 去掉 1 英寸页边距后的可用宽度（DXA）
const BODY_FONT = "宋体";
const HEAD_FONT = "微软雅黑";
const MONO = "Consolas";

// ---------- 行内解析：**粗体** ----------
function runs(text, opts = {}) {
  const out = [];
  const parts = text.replace(/`/g, "").split(/\*\*/);
  parts.forEach((p, i) => {
    if (p === "") return;
    out.push(new TextRun({
      text: p,
      bold: i % 2 === 1 || opts.bold === true,
      font: opts.font || BODY_FONT,
      size: opts.size || 21,
      color: opts.color,
    }));
  });
  if (out.length === 0) out.push(new TextRun({ text: "", font: BODY_FONT, size: 21 }));
  return out;
}

const listRefs = [];
function newRef(prefix) {
  const ref = `${prefix}-${listRefs.length}`;
  listRefs.push(ref);
  return ref;
}

// ---------- 表格 ----------
function splitRow(line) {
  let s = line.trim();
  if (s.startsWith("|")) s = s.slice(1);
  if (s.endsWith("|")) s = s.slice(0, -1);
  return s.split("|").map((c) => c.trim());
}

function buildTable(rows) {
  const header = rows[0];
  const body = rows.slice(1).filter((r) => !r.every((c) => /^-{2,}$/.test(c.replace(/:/g, "")) || c === ""));
  const n = header.length;
  const widths = Array.from({ length: n }, () => Math.floor(USABLE / n));
  widths[n - 1] = USABLE - widths.slice(0, n - 1).reduce((a, b) => a + b, 0);

  const border = { style: BorderStyle.SINGLE, size: 4, color: "BFBFBF" };
  const cellBorders = { top: border, bottom: border, left: border, right: border };

  const mk = (text, i, isHead) =>
    new TableCell({
      borders: cellBorders,
      width: { size: widths[i], type: WidthType.DXA },
      shading: { fill: isHead ? "DCE6F1" : "FFFFFF", type: ShadingType.CLEAR },
      verticalAlign: VerticalAlign.CENTER,
      margins: { top: 60, bottom: 60, left: 100, right: 100 },
      children: [
        new Paragraph({
          spacing: { before: 20, after: 20 },
          children: runs(text, { bold: isHead, size: 19 }),
        }),
      ],
    });

  const tableRows = [
    new TableRow({
      tableHeader: true,
      children: header.map((c, i) => mk(c, i, true)),
    }),
    ...body.map(
      (r) =>
        new TableRow({
          children: header.map((_, i) => mk(r[i] === undefined ? "" : r[i], i, false)),
        })
    ),
  ];

  return new Table({ columnWidths: widths, rows: tableRows, margins: { top: 60, bottom: 60, left: 100, right: 100 } });
}

// ---------- 主循环 ----------
const children = [];
const lines = md.split("\n");
let i = 0;
let titleDone = false;
let bulletRef = newRef("bullet");

while (i < lines.length) {
  const raw = lines[i];
  const line = raw.replace(/\s+$/, "");

  // 代码块
  if (/^```/.test(line.trim())) {
    i++;
    const buf = [];
    while (i < lines.length && !/^```/.test(lines[i].trim())) {
      buf.push(lines[i]);
      i++;
    }
    i++; // 跳过结束 ```
    children.push(
      new Paragraph({
        spacing: { before: 120, after: 120 },
        shading: { fill: "F5F5F5", type: ShadingType.CLEAR },
        border: {
          top: { style: BorderStyle.SINGLE, size: 4, color: "E0E0E0" },
          bottom: { style: BorderStyle.SINGLE, size: 4, color: "E0E0E0" },
          left: { style: BorderStyle.SINGLE, size: 4, color: "E0E0E0" },
          right: { style: BorderStyle.SINGLE, size: 4, color: "E0E0E0" },
        },
        children: buf.length
          ? buf.flatMap((l, idx) => [
              new TextRun({ text: l, font: MONO, size: 18, break: idx === 0 ? 0 : 1 }),
            ])
          : [new TextRun({ text: " ", font: MONO, size: 18 })],
      })
    );
    continue;
  }

  // 表格
  if (line.trim().startsWith("|")) {
    const rows = [];
    while (i < lines.length && lines[i].trim().startsWith("|")) {
      rows.push(splitRow(lines[i]));
      i++;
    }
    children.push(buildTable(rows));
    children.push(new Paragraph({ spacing: { after: 120 }, children: [new TextRun("")] }));
    continue;
  }

  // 空行
  if (line.trim() === "") {
    i++;
    continue;
  }

  // 分隔线
  if (/^(-{3,}|\*{3,})$/.test(line.trim())) {
    children.push(
      new Paragraph({
        spacing: { before: 120, after: 120 },
        border: { bottom: { style: BorderStyle.SINGLE, size: 6, color: "CCCCCC" } },
        children: [new TextRun("")],
      })
    );
    i++;
    continue;
  }

  // 标题
  const h = line.match(/^(#{1,4})\s+(.*)$/);
  if (h) {
    const level = h[1].length;
    const text = h[2];
    if (level === 1 && !titleDone) {
      titleDone = true;
      children.push(
        new Paragraph({
          heading: HeadingLevel.TITLE,
          alignment: AlignmentType.CENTER,
          spacing: { before: 0, after: 240 },
          children: runs(text, { bold: true, font: HEAD_FONT, size: 40 }),
        })
      );
    } else {
      const lvl = level === 1 ? HeadingLevel.HEADING_1 : level === 2 ? HeadingLevel.HEADING_1 : level === 3 ? HeadingLevel.HEADING_2 : HeadingLevel.HEADING_3;
      const size = level <= 2 ? 30 : level === 3 ? 25 : 22;
      children.push(
        new Paragraph({
          heading: lvl,
          spacing: { before: level <= 2 ? 320 : 240, after: 140 },
          children: runs(text, { bold: true, font: HEAD_FONT, size }),
        })
      );
    }
    i++;
    continue;
  }

  // 引用
  if (line.trim().startsWith(">")) {
    const text = line.replace(/^\s*>\s?/, "");
    children.push(
      new Paragraph({
        spacing: { before: 80, after: 80 },
        indent: { left: 360 },
        border: { left: { style: BorderStyle.SINGLE, size: 12, color: "8EA9DB" } },
        children: runs(text, { size: 19 }),
      })
    );
    i++;
    continue;
  }

  // 无序列表（含缩进）
  const b = line.match(/^(\s*)[-*]\s+(.*)$/);
  if (b) {
    const lvl = Math.min(Math.floor(b[1].length / 2), 2);
    children.push(
      new Paragraph({
        numbering: { reference: bulletRef, level: lvl },
        spacing: { before: 30, after: 30 },
        children: runs(b[2]),
      })
    );
    i++;
    continue;
  }

  // 有序列表
  const o = line.match(/^(\s*)\d+\.\s+(.*)$/);
  if (o) {
    if (!o._ref) {
      // 每个连续块一个新引用：用序号列表缓存
    }
    if (children._lastOrdered === undefined || children._orderedBroken) {
      children._lastOrdered = newRef("ordered");
      children._orderedBroken = false;
    }
    children.push(
      new Paragraph({
        numbering: { reference: children._lastOrdered, level: Math.min(Math.floor(o[1].length / 2), 2) },
        spacing: { before: 30, after: 30 },
        children: runs(o[2]),
      })
    );
    i++;
    continue;
  }
  children._orderedBroken = true;

  // 普通段落
  children.push(
    new Paragraph({
      spacing: { before: 40, after: 100, line: 300 },
      children: runs(line.trim()),
    })
  );
  i++;
}

// ---------- 文档 ----------
const doc = new Document({
  styles: {
    default: {
      document: { run: { font: BODY_FONT, size: 21 }, paragraph: { spacing: { line: 300 } } },
    },
    paragraphStyles: [
      {
        id: "Title", name: "Title", basedOn: "Normal",
        run: { size: 40, bold: true, font: HEAD_FONT, color: "1F3864" },
        paragraph: { spacing: { before: 0, after: 240 }, alignment: AlignmentType.CENTER },
      },
      {
        id: "Heading1", name: "Heading 1", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { size: 30, bold: true, font: HEAD_FONT, color: "1F3864" },
        paragraph: { spacing: { before: 320, after: 140 }, outlineLevel: 0 },
      },
      {
        id: "Heading2", name: "Heading 2", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { size: 25, bold: true, font: HEAD_FONT, color: "2E5496" },
        paragraph: { spacing: { before: 240, after: 120 }, outlineLevel: 1 },
      },
      {
        id: "Heading3", name: "Heading 3", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { size: 22, bold: true, font: HEAD_FONT, color: "333333" },
        paragraph: { spacing: { before: 180, after: 100 }, outlineLevel: 2 },
      },
    ],
  },
  numbering: {
    config: [
      {
        reference: bulletRef,
        levels: [0, 1, 2].map((lvl) => ({
          level: lvl,
          format: LevelFormat.BULLET,
          text: lvl === 0 ? "•" : lvl === 1 ? "◦" : "▪",
          alignment: AlignmentType.LEFT,
          style: { paragraph: { indent: { left: 360 + lvl * 360, hanging: 240 } } },
        })),
      },
      ...listRefs
        .filter((r) => r.startsWith("ordered"))
        .map((ref) => ({
          reference: ref,
          levels: [0, 1, 2].map((lvl) => ({
            level: lvl,
            format: LevelFormat.DECIMAL,
            text: lvl === 0 ? "%1." : lvl === 1 ? "%1.%2." : "%1.%2.%3.",
            alignment: AlignmentType.LEFT,
            style: { paragraph: { indent: { left: 360 + lvl * 360, hanging: 300 } } },
          })),
        })),
    ],
  },
  sections: [
    {
      properties: {
        page: {
          size: { width: 11906, height: 16838 },
          margin: { top: 1440, right: 1440, bottom: 1440, left: 1440 },
        },
      },
      headers: {
        default: new Header({
          children: [
            new Paragraph({
              alignment: AlignmentType.RIGHT,
              children: [new TextRun({ text: "投产分时计划系统 · 使用手册 V2.0", font: HEAD_FONT, size: 18, color: "808080" })],
            }),
          ],
        }),
      },
      footers: {
        default: new Footer({
          children: [
            new Paragraph({
              alignment: AlignmentType.CENTER,
              children: [
                new TextRun({ text: "第 ", font: BODY_FONT, size: 18 }),
                new TextRun({ children: [PageNumber.CURRENT], font: BODY_FONT, size: 18 }),
                new TextRun({ text: " 页 / 共 ", font: BODY_FONT, size: 18 }),
                new TextRun({ children: [PageNumber.TOTAL_PAGES], font: BODY_FONT, size: 18 }),
                new TextRun({ text: " 页", font: BODY_FONT, size: 18 }),
              ],
            }),
          ],
        }),
      },
      children,
    },
  ],
});

Packer.toBuffer(doc).then((buf) => {
  fs.writeFileSync(outFile, buf);
  console.log("written", outFile, buf.length, "bytes");
});
