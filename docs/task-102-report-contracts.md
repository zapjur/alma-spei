# Financial-report contracts

Task #102 adds portable, provisional contracts; it does not calculate reports or
approve any accounting policy. Filters require exactly one period: an inclusive
calendar date range or an explicitly supplied tax year. The shape does not decide
which source dates or years qualify for either period. Tax-evidence filtering
distinguishes evidenced from unknown; unknown is not a verified negative.

Minimum amounts are nonnegative decimal strings with at most 16 integer and four
fractional digits. Payment facts use the existing signed four-decimal representation.
No contract converts amounts to floating point or specifies a rounding or currency
conversion rule. These are interchange limits, not approved aggregation semantics.

Rows distinguish payment facts, raw tax-source amounts, tax-identification
evidence, and historical observations. Source rows carry batch, worksheet and row
locators; payment provenance may be absent for manual payments. A tax-source amount
has no donor, currency, or period attribution in this contract. Taxpayer/spouse
presence is recorded separately as present, absent, or unknown without inferring a
donor identity. Identification evidence is a separate row with no amount, so
identifying a person does not allocate the source amount. Historical values remain
typed source text and are not payments.
Unknown source values and evidence links remain nullable; none is silently converted
to zero, a negative finding, or an inferred date.

Actual reportability, annual and monthly meanings, date/year basis, tax attribution,
cross-source overlap, refunds, currency handling, export rounding and retention
remain open for hospice staff approval. The service and export cards must resolve
those decisions before treating these provisional shapes as an authoritative report.
