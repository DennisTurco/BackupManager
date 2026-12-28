// Runs on "npm version <x.y.z> --no-git-tag-version": copies the new version of package.json
// into the backend's config.json, the one shown in the app.
import { readFileSync, writeFileSync } from 'node:fs'

const { version } = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'))
const config = new URL('../../src/main/resources/res/config/config.json', import.meta.url)
writeFileSync(config, readFileSync(config, 'utf8').replace(/("VERSION":\s*")[^"]*/, `$1${version}`))
