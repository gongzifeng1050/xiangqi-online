/**
 * 人机对战 AI（浏览器 / Node 双端通用）
 * 采用 Alpha-Beta 剪枝的极小极大搜索 + 子力/位置评估 + 吃子优先排序 + 节点上限保护。
 * 难度：easy=1 层，normal=2 层，hard=3 层。
 * 用法：
 *   浏览器：XQAI.chooseMove(board, side, difficulty)
 *   Node：  require('./public/shared/ai.js')(XQRules).chooseMove(...)
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = function (rules) { return factory(rules); };
  } else {
    root.XQAI = factory(root.XQRules);
  }
})(typeof self !== 'undefined' ? self : globalThis, function (rules) {
  'use strict';

  const VALUE = rules.VALUE;
  const WIN_SCORE = 100000;

  function evaluate(board, aiSide) {
    let score = 0;
    for (let y = 0; y < rules.HEIGHT; y++) {
      for (let x = 0; x < rules.WIDTH; x++) {
        const p = board[y][x];
        if (!p) continue;
        let v = VALUE[p.type] || 0;
        if (p.type === 'pawn') {
          const advance = p.side === 'red' ? (9 - y) : y;
          v += advance * 9;
          if (rules.crossedRiver(p.side, y)) v += 70;
        }
        if (p.type === 'horse' || p.type === 'cannon' || p.type === 'rook') {
          v += (4 - Math.abs(x - 4)) * 5;
        }
        score += p.side === aiSide ? v : -v;
      }
    }
    return score;
  }

  function moveScore(board, move) {
    const attacker = board[move[0][1]][move[0][0]];
    const victim = board[move[1][1]][move[1][0]];
    let s = victim ? (VALUE[victim.type] - VALUE[attacker.type] / 10) : 0;
    if (attacker.type === 'pawn') {
      s += (attacker.side === 'red' ? (9 - move[1][1]) : move[1][1]) * 3;
    }
    return s;
  }

  function orderMoves(board, moves) {
    moves.sort(function (a, b) { return moveScore(board, b) - moveScore(board, a); });
    return moves;
  }

  function search(board, side, depth, alpha, beta, aiSide, ctx) {
    ctx.nodes++;
    const moves = rules.allLegalMoves(board, side);
    // 中国象棋中困毙同样判负，因此无合法走法直接按负局处理
    if (moves.length === 0) {
      return side === aiSide ? -(WIN_SCORE + depth) : (WIN_SCORE + depth);
    }
    if (depth <= 0 || ctx.nodes >= ctx.maxNodes) {
      return evaluate(board, aiSide);
    }
    orderMoves(board, moves);
    const maximizing = side === aiSide;
    let best = maximizing ? -Infinity : Infinity;

    for (let i = 0; i < moves.length; i++) {
      const nb = rules.applyMove(board, moves[i][0], moves[i][1]).board;
      const score = search(nb, rules.other(side), depth - 1, alpha, beta, aiSide, ctx);
      if (maximizing) {
        if (score > best) best = score;
        if (best > alpha) alpha = best;
      } else {
        if (score < best) best = score;
        if (best < beta) beta = best;
      }
      if (beta <= alpha || ctx.nodes >= ctx.maxNodes) break;
    }
    return best;
  }

  /**
   * 选择一步走法。
   * @returns {{from:number[],to:number[],score:number,nodes:number}|null}
   */
  function chooseMove(board, side, difficulty) {
    const level = difficulty === 'easy' ? 1 : (difficulty === 'hard' ? 3 : 2);
    const ctx = {
      nodes: 0,
      maxNodes: difficulty === 'hard' ? 90000 : 30000
    };
    const moves = orderMoves(board, rules.allLegalMoves(board, side));
    if (!moves.length) return null;

    let bestScore = -Infinity;
    let bestMove = moves[0];
    let alpha = -Infinity;
    const beta = Infinity;

    for (let i = 0; i < moves.length; i++) {
      const nb = rules.applyMove(board, moves[i][0], moves[i][1]).board;
      const score = search(nb, rules.other(side), level - 1, alpha, beta, side, ctx);
      if (score > bestScore) {
        bestScore = score;
        bestMove = moves[i];
      }
      if (score > alpha) alpha = score;
      if (ctx.nodes >= ctx.maxNodes) break;
    }
    return { from: bestMove[0], to: bestMove[1], score: bestScore, nodes: ctx.nodes };
  }

  return { chooseMove: chooseMove, evaluate: evaluate };
});
