import { CSSProperties, Fragment, ReactNode } from 'react';
import './MarkdownBody.css';

// 일일 리포트 body는 고정 6섹션 마크다운 전문이다(계약 원문 3장 — 헤더 문구·표·강조
// 표기까지 정형). 범용 마크다운이 아니라 그 고정 형식(#, ##, blockquote, 목록, 표,
// 굵게, 구분선, 캡션용 이탤릭 한 줄)만 지원하는 가벼운 렌더러라 별도 라이브러리를
// 추가하지 않았다. 표 형식이 바뀌면(예: 정렬 문법 확장) 이 파일만 고치면 된다.

interface MarkdownBodyProps {
  markdown: string;
}

function MarkdownBody({ markdown }: MarkdownBodyProps) {
  return <div className="MarkdownBody">{parseBlocks(markdown)}</div>;
}

function parseBlocks(markdown: string): ReactNode[] {
  const lines = markdown.replace(/\r\n/g, '\n').split('\n');
  const blocks: ReactNode[] = [];
  let i = 0;
  let key = 0;
  const nextKey = () => `md-${key++}`;

  while (i < lines.length) {
    const line = lines[i];

    if (line.trim() === '') {
      i++;
      continue;
    }

    if (line.trim() === '---') {
      blocks.push(<hr key={nextKey()} className="MarkdownBody-hr" />);
      i++;
      continue;
    }

    if (line.startsWith('# ')) {
      blocks.push(<h1 key={nextKey()}>{renderInline(line.slice(2))}</h1>);
      i++;
      continue;
    }

    if (line.startsWith('## ')) {
      blocks.push(<h2 key={nextKey()}>{renderInline(line.slice(3))}</h2>);
      i++;
      continue;
    }

    if (line.startsWith('> ')) {
      const quoteLines: string[] = [];
      while (i < lines.length && lines[i].startsWith('> ')) {
        quoteLines.push(lines[i].slice(2));
        i++;
      }
      blocks.push(<blockquote key={nextKey()}>{renderInline(quoteLines.join(' '))}</blockquote>);
      continue;
    }

    if (line.startsWith('- ')) {
      const items: string[] = [];
      while (i < lines.length && lines[i].startsWith('- ')) {
        items.push(lines[i].slice(2));
        i++;
      }
      blocks.push(
        <ul key={nextKey()}>
          {items.map((item, idx) => (
            <li key={idx}>{renderInline(item)}</li>
          ))}
        </ul>
      );
      continue;
    }

    if (line.startsWith('|')) {
      const tableLines: string[] = [];
      while (i < lines.length && lines[i].startsWith('|')) {
        tableLines.push(lines[i]);
        i++;
      }
      blocks.push(renderTable(tableLines, nextKey()));
      continue;
    }

    // 리포트 하단 캡션 한 줄, 예: `_생성: gpt-5.2 · ... _` — 전체가 밑줄로 감싸인 한 줄.
    if (line.trim().startsWith('_') && line.trim().endsWith('_') && line.trim().length > 1) {
      blocks.push(
        <p key={nextKey()} className="MarkdownBody-caption">
          {renderInline(line.trim().slice(1, -1))}
        </p>
      );
      i++;
      continue;
    }

    const paraLines: string[] = [];
    while (i < lines.length && lines[i].trim() !== '' && !/^(#|##\s|>\s|-\s|\|)/.test(lines[i])) {
      paraLines.push(lines[i]);
      i++;
    }
    if (paraLines.length > 0) {
      blocks.push(<p key={nextKey()}>{renderInline(paraLines.join(' '))}</p>);
    } else {
      // 위 어떤 분기에도 안 걸렸는데 진행이 안 되는 경우(방어) — 무한루프 방지.
      i++;
    }
  }

  return blocks;
}

function renderInline(text: string): ReactNode {
  const parts = text.split(/(\*\*[^*]+\*\*)/g);
  return (
    <>
      {parts.map((part, idx) => {
        if (part.startsWith('**') && part.endsWith('**')) {
          return <strong key={idx}>{part.slice(2, -2)}</strong>;
        }
        return <Fragment key={idx}>{part}</Fragment>;
      })}
    </>
  );
}

type Align = CSSProperties['textAlign'];

function parseAlign(cell: string): Align {
  const trimmed = cell.trim();
  if (/^:-+:$/.test(trimmed)) return 'center';
  if (/^-+:$/.test(trimmed)) return 'right';
  if (/^:-+$/.test(trimmed)) return 'left';
  return undefined;
}

function splitRow(line: string): string[] {
  return line
    .trim()
    .replace(/^\|/, '')
    .replace(/\|$/, '')
    .split('|')
    .map((cell) => cell.trim());
}

function renderTable(lines: string[], key: string): ReactNode {
  const rows = lines.map(splitRow);
  const [headerRow, alignRow, ...bodyRows] = rows;
  if (!headerRow) return null;

  const aligns = (alignRow ?? []).map(parseAlign);

  return (
    <table key={key} className="MarkdownBody-table">
      <thead>
        <tr>
          {headerRow.map((cell, idx) => (
            <th key={idx} style={aligns[idx] ? { textAlign: aligns[idx] } : undefined}>
              {renderInline(cell)}
            </th>
          ))}
        </tr>
      </thead>
      <tbody>
        {bodyRows.map((row, rIdx) => (
          <tr key={rIdx}>
            {row.map((cell, cIdx) => (
              <td key={cIdx} style={aligns[cIdx] ? { textAlign: aligns[cIdx] } : undefined}>
                {renderInline(cell)}
              </td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  );
}

export default MarkdownBody;
