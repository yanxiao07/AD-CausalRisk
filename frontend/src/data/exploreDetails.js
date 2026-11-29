// Copy shared by the floating labels and their detail panels.
export const exploreDetails = {
  fusion: {
    title: '多源融合',
    en: 'Data Fusion',
    badge: '资料可追溯',
    headline: '把分散的资料，汇成一份可复核的快照',
    desc: '从档案、访视量表到特征记录，以同一受试者和评估时点为轴。评估前先查资料出处，再看哪些输入足够完整。',
    flow: [
      { title: '导入资料', text: '核对档案、访视和特征' },
      { title: '检查缺项', text: '定位到字段与原行' },
      { title: '冻结输入', text: '保存来源与可用时点' }
    ],
    highlights: [
      { icon: 'layers', title: '导入与质控', desc: '测试 CSV 可先预检，错误定位到行和字段。研究员可回看质控结果及资料缺项。' },
      { icon: 'shield', title: '冻结输入与来源', desc: '评估绑定授权快照，保留采集日期、首次可用日期、来源和缺失原因。' },
      { icon: 'medal', title: '区分证据和空值', desc: '核验时将未采集、晚到和证据未知分别标记，研究员能看出下一步要补哪一项。' }
    ],
    note: '真实受控资料由获授权人员登记。首次可用证据不足时，时点图谱会标明缺项。'
  },
  causal: {
    title: '时点图谱',
    en: 'Timepoint Graph',
    badge: '可核验 · 可演练',
    headline: '把图谱放回评估当天',
    desc: '从一个人的冻结快照出发，沿边追溯两端的证据。影像采集、结果处理和首次可用可能落在不同时间。',
    flow: [
      { title: '选择快照', text: '确认受试者和索引日' },
      { title: '核对节点', text: '查看来源、日期和质控' },
      { title: '回看路由', text: '辨认候选边与实际有效边' }
    ],
    highlights: [
      { icon: 'route', title: '查看节点和候选边', desc: '研究员可核对来源和质控。索引后才可用、仅有同日日期或证据不足，都会明确标记。' },
      { icon: 'medal', title: '人工样例检验计算', desc: '人工样例展示实际参与预测的边及资料不足时的阻断。' },
      { icon: 'shield', title: '同日顺序保留未知', desc: '只有日期时会保留先后顺序的不确定性。MRI 采集发生在前，结果仍可能在索引后才可用。' }
    ],
    note: '图谱使用共享先验结构。真实快照目前提供证据核验，个人因果效应仍待识别。'
  },
  risk: {
    title: '风险预测',
    en: 'Risk Prediction',
    badge: '24 个月研究演练',
    headline: '从同一份输入，追溯两种风险结果',
    desc: '本机演练调用已训练的表格模型，分别展示 24 个月 AD 与其他病因痴呆的累积发生概率及模型版本。',
    flow: [
      { title: '校验输入', text: '核对快照和模型适用范围' },
      { title: '计算风险', text: '按固定的 24 个月窗口' },
      { title: '保存报告', text: '关联任务、输入与版本' }
    ],
    highlights: [
      { icon: 'layers', title: '结果可追溯', desc: '评估结果与冻结快照、模型版本和任务绑定，历史报告可回读。' },
      { icon: 'shield', title: '阻断时保留空结果', desc: '不满足输入条件的运行会列出缺项，预测值保持为空。' },
      { icon: 'chart', title: '回读已有任务', desc: '同一快照已有评估时，可直接回看原结果。任务运行中也能刷新状态。' }
    ],
    note: '真实图预测、独立外部验证和临床阈值仍需相应证据。'
  },
  explain: {
    title: '同次解释',
    en: 'Prediction Explanation',
    badge: '可复核的评估报告',
    headline: '读懂这一次预测用了什么',
    desc: '在同一次评估报告里核对输入、两类预测与模型贡献。研究员和医生可以沿相应权限回看这份结果的计算依据。',
    flow: [
      { title: '打开报告', text: '定位任务与冻结输入' },
      { title: '阅读贡献', text: '查看方向和影响大小' },
      { title: '核对解释', text: '回看模型版本与证据' }
    ],
    highlights: [
      { icon: 'chart', title: '查看预测贡献', desc: '贡献图展示特征怎样影响这次模型输出，供有权限的人员回读和复核。' },
      { icon: 'route', title: '查看人工图路由诊断', desc: '时点图谱样例可以查看实际参与计算的边，以及屏蔽一条路由后的预测变化。' },
      { icon: 'layers', title: '报告随任务回读', desc: '可核对输入、结果和解释是否来自同一次评估，便于复核和复现。' }
    ],
    note: '模型贡献和删边变化只描述计算依赖，个人病因与干预效应需要独立证据。'
  }
}
