/**
 * 中国象棋规则引擎（浏览器 / Node 双端通用 UMD 模块）
 * ------------------------------------------------------------------
 * 坐标约定：
 *   board[y][x]，x = 0..8 从左到右，y = 0..9 从上到下。
 *   黑方在上（y=0..2 为黑方九宫），红方在下（y=7..9 为红方九宫），楚河汉界在 y=4 与 y=5 之间。
 *   红方前进方向为 y 减小，黑方前进方向为 y 增大。
 * 规则覆盖：
 *   帅/将九宫直走、士斜走九宫、象走田且不过河不塞象眼、马走日且不蹩马腿、
 *   车直线、炮隔一子打、兵卒过河可横走、白脸将（将帅不能对面）、
 *   走后不得使己方被将军、将军/将死/困毙（困毙判负）/三次重复/60 回合无吃子无兵动和棋。
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.XQRules = factory();
  }
})(typeof self !== 'undefined' ? self : globalThis, function () {
  'use strict';

  const WIDTH = 9;
  const HEIGHT = 10;
  const SIDES = ['red', 'black'];

  const VALUE = {
    king: 100000,
    rook: 900,
    cannon: 450,
    horse: 400,
    advisor: 130,
    elephant: 130,
    pawn: 100
  };

  const LABELS = {
    red: { king: '帅', advisor: '仕', elephant: '相', horse: '马', rook: '车', cannon: '炮', pawn: '兵' },
    black: { king: '将', advisor: '士', elephant: '象', horse: '马', rook: '车', cannon: '炮', pawn: '卒' }
  };

  const CHAR_TO_PIECE = {
    K: ['red', 'king'], A: ['red', 'advisor'], B: ['red', 'elephant'], N: ['red', 'horse'],
    R: ['red', 'rook'], C: ['red', 'cannon'], P: ['red', 'pawn'],
    k: ['black', 'king'], a: ['black', 'advisor'], b: ['black', 'elephant'], n: ['black', 'horse'],
    r: ['black', 'rook'], c: ['black', 'cannon'], p: ['black', 'pawn']
  };

  const CODE = {
    king: 'K', advisor: 'A', elephant: 'B', horse: 'N', rook: 'R', cannon: 'C', pawn: 'P'
  };

  function createPiece(side, type) {
    return { side: side, type: type };
  }

  function other(side) {
    return side === 'red' ? 'black' : 'red';
  }

  function label(piece) {
    if (!piece) return '';
    return LABELS[piece.side][piece.type];
  }

  function inBoard(x, y) {
    return x >= 0 && x < WIDTH && y >= 0 && y < HEIGHT;
  }

  function isOwn(piece, side) {
    return !!piece && piece.side === side;
  }

  function isEnemy(piece, side) {
    return !!piece && piece.side !== side;
  }

  /** 是否已过河。红方过河：y<=4；黑方过河：y>=5 */
  function crossedRiver(side, y) {
    return side === 'red' ? y <= 4 : y >= 5;
  }

  /** 九宫范围：黑 x3..5,y0..2；红 x3..5,y7..9 */
  function inPalace(side, x, y) {
    if (x < 3 || x > 5) return false;
    return side === 'black' ? (y >= 0 && y <= 2) : (y >= 7 && y <= 9);
  }

  function cloneBoard(board) {
    return board.map(function (row) { return row.slice(); });
  }

  function findKing(board, side) {
    for (let y = 0; y < HEIGHT; y++) {
      for (let x = 0; x < WIDTH; x++) {
        const p = board[y][x];
        if (p && p.side === side && p.type === 'king') return { x: x, y: y };
      }
    }
    return null;
  }

  function initialBoard() {
    const b = Array.from({ length: HEIGHT }, function () { return Array(WIDTH).fill(null); });
    const back = ['rook', 'horse', 'elephant', 'advisor', 'king', 'advisor', 'elephant', 'horse', 'rook'];
    back.forEach(function (t, x) {
      b[0][x] = createPiece('black', t);
      b[9][x] = createPiece('red', t);
    });
    b[2][1] = createPiece('black', 'cannon');
    b[2][7] = createPiece('black', 'cannon');
    b[7][1] = createPiece('red', 'cannon');
    b[7][7] = createPiece('red', 'cannon');
    [0, 2, 4, 6, 8].forEach(function (x) {
      b[3][x] = createPiece('black', 'pawn');
      b[6][x] = createPiece('red', 'pawn');
    });
    return b;
  }

  /**
   * 由 10 行、每行 9 字符的字符串数组构造棋盘。
   * 大写=红，小写=黑；K/A/B/N/R/C/P 对应 帅/仕/相/马/车/炮/兵，'.' 为空。
   */
  function fromRows(rows) {
    if (!Array.isArray(rows) || rows.length !== HEIGHT) throw new Error('棋盘必须是 10 行');
    return rows.map(function (row) {
      if (row.length !== WIDTH) throw new Error('每行必须有 9 个字符');
      return row.split('').map(function (ch) {
        const def = CHAR_TO_PIECE[ch];
        return def ? createPiece(def[0], def[1]) : null;
      });
    });
  }

  function toRows(board) {
    return board.map(function (row) {
      return row.map(function (p) { return p ? CODE[p.type].replace(/[A-Z]/, function (c) { return p.side === 'red' ? c : c.toLowerCase(); }) : '.'; }).join('');
    });
  }

  /** 伪合法走法（不考虑走后己方是否被将军） */
  function pseudoMoves(board, x, y) {
    const p = board[y] && board[y][x];
    if (!p) return [];
    const out = [];
    const side = p.side;

    function push(tx, ty) {
      if (!inBoard(tx, ty)) return;
      const q = board[ty][tx];
      if (!q || q.side !== side) out.push([tx, ty]);
    }

    function slide(dx, dy, isCannon) {
      let cx = x + dx, cy = y + dy;
      let screen = false;
      while (inBoard(cx, cy)) {
        const q = board[cy][cx];
        if (!isCannon) {
          if (!q) { out.push([cx, cy]); }
          else { push(cx, cy); break; }
        } else if (!screen) {
          if (!q) { out.push([cx, cy]); }
          else { screen = true; }
        } else if (q) {
          push(cx, cy);
          break;
        }
        cx += dx;
        cy += dy;
      }
    }

    const ORTHO = [[0, 1], [0, -1], [1, 0], [-1, 0]];

    switch (p.type) {
      case 'king': {
        ORTHO.forEach(function (d) {
          const tx = x + d[0], ty = y + d[1];
          if (inPalace(side, tx, ty)) push(tx, ty);
        });
        // 白脸将：同一路且中间无子时，将帅可直接“照面”（用于将军检测与合法性过滤）
        const foeKing = findKing(board, other(side));
        if (foeKing && foeKing.x === x) {
          let blocked = false;
          const lo = Math.min(y, foeKing.y), hi = Math.max(y, foeKing.y);
          for (let yy = lo + 1; yy < hi; yy++) {
            if (board[yy][x]) { blocked = true; break; }
          }
          if (!blocked) out.push([foeKing.x, foeKing.y]);
        }
        break;
      }
      case 'advisor': {
        [[1, 1], [1, -1], [-1, 1], [-1, -1]].forEach(function (d) {
          const tx = x + d[0], ty = y + d[1];
          if (inPalace(side, tx, ty)) push(tx, ty);
        });
        break;
      }
      case 'elephant': {
        [[2, 2], [2, -2], [-2, 2], [-2, -2]].forEach(function (d) {
          const tx = x + d[0], ty = y + d[1];
          if (!inBoard(tx, ty)) return;
          // 象不过河
          if (side === 'red' ? ty < 5 : ty > 4) return;
          // 塞象眼
          const eyeX = x + d[0] / 2, eyeY = y + d[1] / 2;
          if (board[eyeY][eyeX]) return;
          push(tx, ty);
        });
        break;
      }
      case 'horse': {
        [[2, 1], [2, -1], [-2, 1], [-2, -1], [1, 2], [1, -2], [-1, 2], [-1, -2]].forEach(function (d) {
          if (!inBoard(x + d[0], y + d[1])) return;
          // 蹩马腿：先走两格的方向上，相邻点必须为空
          const legX = Math.abs(d[0]) === 2 ? x + Math.sign(d[0]) : x;
          const legY = Math.abs(d[1]) === 2 ? y + Math.sign(d[1]) : y;
          if (board[legY][legX]) return;
          push(x + d[0], y + d[1]);
        });
        break;
      }
      case 'rook': {
        ORTHO.forEach(function (d) { slide(d[0], d[1], false); });
        break;
      }
      case 'cannon': {
        ORTHO.forEach(function (d) { slide(d[0], d[1], true); });
        break;
      }
      case 'pawn': {
        const forward = side === 'red' ? -1 : 1;
        push(x, y + forward);
        if (crossedRiver(side, y)) {
          push(x - 1, y);
          push(x + 1, y);
        }
        break;
      }
      default:
        break;
    }
    return out;
  }

  function applyMove(board, from, to) {
    const nb = cloneBoard(board);
    const captured = nb[to[1]][to[0]];
    nb[to[1]][to[0]] = nb[from[1]][from[0]];
    nb[from[1]][from[0]] = null;
    return { board: nb, captured: captured };
  }

  /** 该方帅/将是否被攻击（含白脸将） */
  function isKingAttacked(board, side) {
    const k = findKing(board, side);
    if (!k) return true;
    const foe = other(side);
    for (let y = 0; y < HEIGHT; y++) {
      for (let x = 0; x < WIDTH; x++) {
        const p = board[y][x];
        if (!isOwn(p, foe)) continue;
        const moves = pseudoMoves(board, x, y);
        for (let i = 0; i < moves.length; i++) {
          if (moves[i][0] === k.x && moves[i][1] === k.y) return true;
        }
      }
    }
    return false;
  }

  /** 真正合法的走法：伪合法且走完后己方不被将军 */
  function legalMoves(board, x, y) {
    const p = board[y] && board[y][x];
    if (!p) return [];
    return pseudoMoves(board, x, y).filter(function (to) {
      const nb = applyMove(board, [x, y], to).board;
      return !isKingAttacked(nb, p.side);
    });
  }

  function allLegalMoves(board, side) {
    const out = [];
    for (let y = 0; y < HEIGHT; y++) {
      for (let x = 0; x < WIDTH; x++) {
        if (!isOwn(board[y][x], side)) continue;
        legalMoves(board, x, y).forEach(function (to) {
          out.push([[x, y], to]);
        });
      }
    }
    return out;
  }

  function isLegalMove(board, from, to, side) {
    if (!Array.isArray(from) || !Array.isArray(to)) return false;
    if (!inBoard(from[0], from[1]) || !inBoard(to[0], to[1])) return false;
    const p = board[from[1]][from[0]];
    if (!isOwn(p, side)) return false;
    return legalMoves(board, from[0], from[1]).some(function (m) {
      return m[0] === to[0] && m[1] === to[1];
    });
  }

  /** 双方均无车、马、炮、兵（卒）时视为子力不足和棋 */
  function insufficientMaterial(board) {
    const decisive = { rook: true, cannon: true, horse: true, pawn: true };
    for (let y = 0; y < HEIGHT; y++) {
      for (let x = 0; x < WIDTH; x++) {
        const p = board[y][x];
        if (p && decisive[p.type]) return false;
      }
    }
    return true;
  }

  /**
   * 局面判定。options: { halfmoveClock, repetition }
   * 返回 { over, inCheck, winner, reason }
   * winner: 'red' | 'black' | 'draw'
   * reason: checkmate | stalemate | sixty-move | repetition | insufficient-material | null
   * 注意：中国象棋中困毙（无棋可走但未被将军）判负，与国际象棋的和棋不同。
   */
  function status(board, sideToMove, options) {
    const opts = options || {};
    const inCheck = isKingAttacked(board, sideToMove);
    if (allLegalMoves(board, sideToMove).length === 0) {
      return {
        over: true,
        inCheck: inCheck,
        winner: other(sideToMove),
        reason: inCheck ? 'checkmate' : 'stalemate'
      };
    }
    if ((opts.halfmoveClock || 0) >= 120) {
      return { over: true, inCheck: inCheck, winner: 'draw', reason: 'sixty-move' };
    }
    if ((opts.repetition || 0) >= 3) {
      return { over: true, inCheck: inCheck, winner: 'draw', reason: 'repetition' };
    }
    if (insufficientMaterial(board)) {
      return { over: true, inCheck: inCheck, winner: 'draw', reason: 'insufficient-material' };
    }
    return { over: false, inCheck: inCheck, winner: null, reason: null };
  }

  /** 局面指纹（含轮走方），用于三次重复判定 */
  function boardKey(board, side) {
    const rows = board.map(function (row) {
      return row.map(function (p) {
        if (!p) return '--';
        return (p.side === 'red' ? 'R' : 'B') + CODE[p.type];
      }).join('');
    });
    return rows.join('/') + '|' + side;
  }

  const CN_NUM = ['', '一', '二', '三', '四', '五', '六', '七', '八', '九'];

  function fileNumber(side, x) {
    // 红方从右到左为一至九（红在下方），黑方从左到右为一至九（黑在上方）
    return side === 'red' ? 9 - x : x + 1;
  }

  // 传统记谱习惯：红方用汉字数字，黑方用阿拉伯数字
  function numText(side, n) {
    return side === 'red' ? CN_NUM[n] : String(n);
  }

  /** 中文记谱，例如「炮二平五」「马8进7」「前车进一」 */
  function chineseNotation(board, from, to) {
    const p = board[from[1]] && board[from[1]][from[0]];
    if (!p) return '';
    const side = p.side;
    const name = label(p);
    const sameFile = [];
    for (let y = 0; y < HEIGHT; y++) {
      if (board[y][from[0]] && board[y][from[0]].side === side && board[y][from[0]].type === p.type) {
        sameFile.push(y);
      }
    }
    let prefix;
    if (sameFile.length === 2) {
      const frontY = side === 'red' ? Math.min.apply(null, sameFile) : Math.max.apply(null, sameFile);
      prefix = (from[1] === frontY ? '前' : '后') + name;
    } else {
      prefix = name + numText(side, fileNumber(side, from[0]));
    }

    const tf = numText(side, fileNumber(side, to[0]));
    let action, num;
    if (from[1] === to[1]) {
      action = '平';
      num = tf;
    } else {
      const advancing = side === 'red' ? to[1] < from[1] : to[1] > from[1];
      action = advancing ? '进' : '退';
      const diagonal = (p.type === 'horse' || p.type === 'advisor' || p.type === 'elephant');
      num = diagonal ? tf : numText(side, Math.abs(to[1] - from[1]));
    }
    return prefix + action + num;
  }

  function coordNotation(from, to) {
    return '(' + from[0] + ',' + from[1] + ')→(' + to[0] + ',' + to[1] + ')';
  }

  return {
    WIDTH: WIDTH,
    HEIGHT: HEIGHT,
    SIDES: SIDES,
    VALUE: VALUE,
    LABELS: LABELS,
    createPiece: createPiece,
    other: other,
    label: label,
    inBoard: inBoard,
    isOwn: isOwn,
    isEnemy: isEnemy,
    crossedRiver: crossedRiver,
    inPalace: inPalace,
    cloneBoard: cloneBoard,
    findKing: findKing,
    initialBoard: initialBoard,
    fromRows: fromRows,
    toRows: toRows,
    pseudoMoves: pseudoMoves,
    applyMove: applyMove,
    isKingAttacked: isKingAttacked,
    legalMoves: legalMoves,
    allLegalMoves: allLegalMoves,
    isLegalMove: isLegalMove,
    insufficientMaterial: insufficientMaterial,
    status: status,
    boardKey: boardKey,
    chineseNotation: chineseNotation,
    coordNotation: coordNotation
  };
});
