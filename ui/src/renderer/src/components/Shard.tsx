import { useConfig } from '../context/ConfigContext'
import { useTranslation } from '../context/TranslationContext'

// Shard symbol (the S), from the Shard Design System. The loader moves its two halves separately.
const SYMBOL = 'M622 0 498.5 210 270 323.5 500.5 263 548 240.5 460 475.5 0 660 123.5 449.5 368 328.5 137.5 389 73.5 419.5 161.5 184.5Z'
const TOP_HALF = 'M622 0 498.5 210 270 323.5 368 328.5 137.5 389 73.5 419.5 161.5 184.5Z'
const BOTTOM_HALF = 'M0 660 123.5 449.5 368 328.5 270 323.5 500.5 263 548 240.5 460 475.5Z'

export function ShardSymbol({ size = 14 }: { size?: number }) {
  return (
    <svg width={size * 0.942} height={size} viewBox="0 0 622 660" fill="currentColor" aria-hidden="true">
      <path d={SYMBOL} />
    </svg>
  )
}

/** For waits longer than a second; short ones keep the plain spinner */
export function ShardLoader({ size = 40 }: { size?: number }) {
  return (
    <svg className="shard-loader" width={size * 0.942} height={size} viewBox="0 0 622 660" aria-hidden="true">
      <path className="a" d={TOP_HALF} />
      <path className="b" d={BOTTOM_HALF} />
    </svg>
  )
}

export function ShardSignature() {
  const { t } = useTranslation()
  const { version, links } = useConfig()
  return (
    <div className="shard-signature">
      <ShardSymbol />
      <span>{t('ReactUI.ProductBy', 'a product by')} <b>SHARD</b></span>
      {version && <span>· v{version}</span>}
      {links.website && <span>· <a href={links.website} target="_blank" rel="noreferrer">shardpc.it</a></span>}
    </div>
  )
}
