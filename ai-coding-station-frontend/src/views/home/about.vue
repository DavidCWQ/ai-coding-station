<script setup lang="ts">
import { BulbOutlined, HeartOutlined, TeamOutlined } from '@ant-design/icons-vue'
</script>

<template>
  <div class="about">
    <header class="about__hero">
      <p class="about__eyebrow">关于我们</p>
      <h1 class="about__title">AI Coding Station</h1>
      <p class="about__tagline">
        这里是迭代 AI 网页应用的全栈实践工作台，也是面向创作者的开放试验场。
      </p>
    </header>

    <div class="about__body">
      <section class="about__block" aria-labelledby="about-mission">
        <h2 id="about-mission" class="about__heading">我们在做什么</h2>
        <p class="about__text">
          AI Coding Station 面向个人创作者、小团队与技术爱好者：
          在 <strong>应用工坊</strong> 里，用对话快速生成可部署的网站，并支持按版本修改、查看执行过程、补充图片和确认后发布，让原型从「能看」走到「能用、能分享」。
        </p>
        <p class="about__text">
          本站以「AI 应用开发测试记录台」为核心定位，是可持续迭代的工程实验场，也会逐步作为个人技术博客，分享学习笔记与开源项目经验。
        </p>
        <p class="about__text">
          项目由个人维护，主要用于学习、演示与技术沉淀；在不追求商业化的前提下，持续以工程化标准完善体验与稳定性，并根据实践反馈稳步拓展更多方向。
        </p>
      </section>

      <section class="about__values" aria-label="理念">
        <ul class="about__value-list">
          <li class="about__value-card">
            <div class="about__value-icon" aria-hidden="true">
              <BulbOutlined />
            </div>
            <div class="about__value-copy">
              <h3 class="about__value-title">简约不简单</h3>
              <p class="about__value-desc">默认界面克制，关键能力一步可达；复杂能力藏在需要时出现。</p>
            </div>
          </li>
          <li class="about__value-card">
            <div class="about__value-icon" aria-hidden="true">
              <TeamOutlined />
            </div>
            <div class="about__value-copy">
              <h3 class="about__value-title">面向真实场景</h3>
              <p class="about__value-desc">功能围绕「创建—部署—使用」闭环迭代，并持续扩展垂直场景。</p>
            </div>
          </li>
          <li class="about__value-card">
            <div class="about__value-icon" aria-hidden="true">
              <HeartOutlined />
            </div>
            <div class="about__value-copy">
              <h3 class="about__value-title">长期主义</h3>
              <p class="about__value-desc">财税助理、「问道」等方向正在规划中，欢迎继续关注本站迭代。</p>
            </div>
          </li>
        </ul>
      </section>

      <section class="about__soon" aria-labelledby="about-soon-title">
        <h2 id="about-soon-title" class="about__heading">路线图</h2>
        <p class="about__text about__text--tight">
          以下模块仍在设计与开发中，上线后会第一时间在站内开放入口。
        </p>
        <ul class="about__soon-list">
          <li class="about__soon-item">
            <span class="about__soon-name">财税助理</span>
            <a-tag>敬请期待</a-tag>
          </li>
          <li class="about__soon-item">
            <span class="about__soon-name">「问道」</span>
            <a-tag>有待开发</a-tag>
          </li>
        </ul>
      </section>

      <footer class="about__footer">
        <RouterLink to="/project" class="about__back">返回首页</RouterLink>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.about {
  --about-accent: #2563eb;
  --about-accent-soft: rgba(37, 99, 235, 0.08);
  --about-text: rgba(0, 0, 0, 0.88);
  --about-muted: rgba(0, 0, 0, 0.55);
  --about-border: rgba(5, 5, 5, 0.06);
  --about-radius: 16px;
  max-width: 720px;
  margin: 0 auto;
  padding-bottom: 24px;
}

.about__hero {
  text-align: center;
  padding: 12px 0 36px;
  margin-bottom: 8px;
  border-bottom: 1px solid var(--about-border);
}

.about__eyebrow {
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--about-accent);
  margin-bottom: 12px;
}

.about__title {
  font-size: clamp(1.85rem, 4.5vw, 2.5rem);
  font-weight: 700;
  letter-spacing: -0.03em;
  color: var(--about-text);
  margin-bottom: 12px;
  background: linear-gradient(120deg, #1e293b 0%, #334155 40%, #2563eb 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}

.about__tagline {
  font-size: 16px;
  line-height: 1.65;
  color: var(--about-muted);
  max-width: 36em;
  margin: 0 auto;
}

.about__body {
  padding-top: 8px;
}

.about__block {
  margin-bottom: 40px;
}

.about__heading {
  font-size: 1.125rem;
  font-weight: 700;
  color: var(--about-text);
  letter-spacing: -0.02em;
  margin-bottom: 14px;
}

.about__text {
  font-size: 15px;
  line-height: 1.75;
  color: var(--about-muted);
  margin: 0 0 14px;
}

.about__text:last-child {
  margin-bottom: 0;
}

.about__text--tight {
  margin-bottom: 16px;
}

.about__text strong {
  color: rgba(0, 0, 0, 0.78);
  font-weight: 600;
}

.about__values {
  margin-bottom: 40px;
}

.about__value-list {
  list-style: none;
  padding: 0;
  margin: 0;
  display: grid;
  gap: 12px;
}

.about__value-card {
  display: flex;
  gap: 16px;
  align-items: flex-start;
  padding: 18px 20px;
  border-radius: var(--about-radius);
  border: 1px solid var(--about-border);
  background: #fff;
  box-shadow: 0 10px 26px rgba(15, 23, 42, 0.05);
  transition:
    transform 0.28s cubic-bezier(0.2, 0.8, 0.2, 1),
    box-shadow 0.28s ease,
    border-color 0.28s ease;
}

@media (hover: hover) {
  .about__value-card:hover,
  .about__soon-item:hover {
    transform: translateY(-4px);
    border-color: rgba(37, 99, 235, 0.18);
    box-shadow: 0 16px 32px rgba(15, 23, 42, 0.08);
  }
}

.about__value-copy {
  min-width: 0;
}

.about__value-icon {
  flex-shrink: 0;
  width: 40px;
  height: 40px;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  color: var(--about-accent);
  background: var(--about-accent-soft);
}

.about__value-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--about-text);
  margin: 0 0 6px;
}

.about__value-desc {
  font-size: 14px;
  line-height: 1.65;
  color: var(--about-muted);
  margin: 0;
}

.about__soon {
  margin-bottom: 36px;
  padding: 22px 22px 20px;
  border-radius: var(--about-radius);
  border: 1px dashed rgba(37, 99, 235, 0.25);
  background: rgba(37, 99, 235, 0.03);
}

.about__soon-list {
  list-style: none;
  padding: 0;
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.about__soon-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 14px;
  border-radius: 12px;
  background: #fff;
  border: 1px solid var(--about-border);
  box-shadow: 0 6px 16px rgba(15, 23, 42, 0.04);
  transition:
    transform 0.28s cubic-bezier(0.2, 0.8, 0.2, 1),
    box-shadow 0.28s ease,
    border-color 0.28s ease;
}

@media (max-width: 768px) {
  .about__hero {
    padding: 4px 0 24px;
  }

  .about__value-card {
    padding: 16px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .about__value-card,
  .about__soon-item {
    transition: none;
  }

  .about__value-card:hover,
  .about__soon-item:hover {
    transform: none;
  }
}

.about__soon-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--about-text);
}

.about__footer {
  text-align: center;
  padding-top: 8px;
  border-top: 1px solid var(--about-border);
}

.about__back {
  font-size: 14px;
  font-weight: 500;
  color: var(--about-accent);
  text-decoration: none;
}

.about__back:hover {
  text-decoration: underline;
}
</style>
