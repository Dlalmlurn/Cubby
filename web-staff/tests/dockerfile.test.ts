import { existsSync, readdirSync, readFileSync } from 'node:fs'
import { dirname, basename, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from 'vitest'

const repoRoot = fileURLToPath(new URL('../..', import.meta.url))

function matchesContextEntry(pattern: string): boolean {
  if (!pattern.includes('*')) {
    return existsSync(resolve(repoRoot, pattern))
  }
  const dir = resolve(repoRoot, dirname(pattern))
  if (!existsSync(dir)) return false
  const regex = new RegExp(`^${basename(pattern).replace(/[.+?^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*')}$`)
  return readdirSync(dir).some(entry => regex.test(entry))
}

test('部署冒烟 / Bug #69 回归：web-staff/Dockerfile 的 COPY 源路径在 Compose 仓库根目录上下文中存在', () => {
  const compose = readFileSync(resolve(repoRoot, 'deploy/docker-compose.yml'), 'utf-8')
  expect(compose).toMatch(/dockerfile:\s*web-staff\/Dockerfile/)

  const dockerfile = readFileSync(resolve(repoRoot, 'web-staff/Dockerfile'), 'utf-8')
  expect(dockerfile).toContain('COPY web-staff/nginx.conf /etc/nginx/conf.d/default.conf')

  const copySources = dockerfile
    .split(/\r?\n/)
    .map(line => line.trim())
    .filter(line => /^COPY\s+/i.test(line) && !/--from=/i.test(line))
    .flatMap(line => {
      const tokens = line.replace(/^COPY\s+/i, '').split(/\s+/).filter(token => !token.startsWith('--'))
      return tokens.slice(0, -1)
    })

  expect(copySources.length).toBeGreaterThan(0)
  for (const src of copySources) {
    expect(matchesContextEntry(src), `构建上下文中缺少 ${src}`).toBe(true)
  }
})
