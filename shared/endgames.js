/**
 * 残局挑战题库（浏览器 / Node 双端通用）
 * 每个残局给出 10 行棋盘字符串，大写红方、小写黑方，'.' 表示空格。
 * 目标统一为：红方先行，将死黑方。
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.XQEndgames = factory();
  }
})(typeof self !== 'undefined' ? self : globalThis, function () {
  'use strict';

  const ENDGAMES = [
    {
      id: 'rook-basic',
      name: '单车杀将',
      level: '入门',
      description: '单车残局，利用车的直线控制压缩黑将活动空间。红方先行，目标：将死黑方。',
      rows: [
        '....k....',
        'R........',
        '...a.....',
        '.........',
        '.........',
        '.........',
        '.........',
        '.........',
        '.........',
        '...K.....'
      ]
    },
    {
      id: 'horse-cannon',
      name: '马后炮',
      level: '进阶',
      description: '经典「马后炮」杀法：先把马跳到将门作为炮架并控制两肋，再由炮隔马照将。红方先行，目标：将死黑方。',
      rows: [
        '....k....',
        '.........',
        '.........',
        '..N......',
        '.........',
        '....C....',
        '.........',
        '.........',
        '.........',
        'K........'
      ]
    },
    {
      id: 'double-rook',
      name: '双车错',
      level: '进阶',
      description: '双车轮换照将，交替封锁九宫两路。红方先行，目标：将死黑方。',
      rows: [
        '....k....',
        '.........',
        '...a.a...',
        '.........',
        'R.......R',
        '.........',
        '.........',
        '.........',
        '.........',
        '...K.....'
      ]
    },
    {
      id: 'pawns-attack',
      name: '兵临城下',
      level: '挑战',
      description: '三兵已过河逼近九宫，需要协同推进、互相掩护。红方先行，目标：将死黑方。',
      rows: [
        '....k....',
        '...a.a...',
        '.........',
        '....P....',
        '...P.P...',
        '.........',
        '.........',
        '.........',
        '.........',
        '....K....'
      ]
    }
  ];

  function list() {
    return ENDGAMES.map(function (e) {
      return { id: e.id, name: e.name, level: e.level, description: e.description };
    });
  }

  function get(id) {
    return ENDGAMES.find(function (e) { return e.id === id; }) || null;
  }

  return { list: list, get: get, all: ENDGAMES };
});
