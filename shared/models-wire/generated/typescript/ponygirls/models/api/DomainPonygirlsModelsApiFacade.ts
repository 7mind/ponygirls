

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../../BaboonCodecsFacade.js';
import { Adoption, Adoption_JsonCodec, Adoption_UEBACodec } from './Adoption.js';
import { Annotation, Annotation_JsonCodec, Annotation_UEBACodec } from './Annotation.js';
import { Busiest, Busiest_JsonCodec, Busiest_UEBACodec } from './Busiest.js';
import { Calls, Calls_JsonCodec, Calls_UEBACodec } from './Calls.js';
import { Details, Details_JsonCodec, Details_UEBACodec } from './Details.js';
import { DurationSeries, DurationSeries_JsonCodec, DurationSeries_UEBACodec } from './DurationSeries.js';
import { DurationStats, DurationStats_JsonCodec, DurationStats_UEBACodec } from './DurationStats.js';
import { Earlier, Earlier_JsonCodec, Earlier_UEBACodec } from './Earlier.js';
import { Embedding, Embedding_JsonCodec, Embedding_UEBACodec } from './Embedding.js';
import { Failure, Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { History, History_JsonCodec, History_UEBACodec } from './History.js';
import { Identity, Identity_JsonCodec, Identity_UEBACodec } from './Identity.js';
import { IndexReading, IndexReading_JsonCodec, IndexReading_UEBACodec } from './IndexReading.js';
import { IndexSeries, IndexSeries_JsonCodec, IndexSeries_UEBACodec } from './IndexSeries.js';
import { ManagementFailure, ManagementFailure_JsonCodec, ManagementFailure_UEBACodec } from './ManagementFailure.js';
import { Manifest, Manifest_JsonCodec, Manifest_UEBACodec } from './Manifest.js';
import { Mark, Mark_JsonCodec, Mark_UEBACodec } from './Mark.js';
import { Span, Span_JsonCodec, Span_UEBACodec } from './Span.js';
import { Summary, Summary_JsonCodec, Summary_UEBACodec } from './Summary.js';
import { Totals, Totals_JsonCodec, Totals_UEBACodec } from './Totals.js';

class DomainPonygirlsModelsApiV1_0_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Adoption_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Adoption_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Annotation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Annotation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Busiest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Busiest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Calls_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Calls_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Details_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Details_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DurationSeries_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DurationSeries_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DurationStats_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DurationStats_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Earlier_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Earlier_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Embedding_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Embedding_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Failure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(History_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => History_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Identity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Identity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexReading_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexReading_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexSeries_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexSeries_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ManagementFailure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ManagementFailure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Manifest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Manifest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Mark_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Mark_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Span_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Span_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Summary_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Summary_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Totals_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Totals_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainPonygirlsModelsApiV1_0_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(Adoption_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Adoption_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Annotation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Annotation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Busiest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Busiest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Calls_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Calls_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Details_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Details_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DurationSeries_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DurationSeries_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DurationStats_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DurationStats_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Earlier_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Earlier_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Embedding_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Embedding_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Failure_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Failure_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(History_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => History_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Identity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Identity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexReading_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexReading_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexSeries_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexSeries_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ManagementFailure_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ManagementFailure_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Manifest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Manifest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Mark_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Mark_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Span_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Span_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Summary_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Summary_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Totals_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Totals_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
    }
}

class DomainPonygirlsModelsApiV1_0_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '1.0.0'; }
}

class DomainPonygirlsModelsApiV1_0_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "ponygirls.models.api/:#Adoption": ['1.0.0'],
        "ponygirls.models.api/:#Annotation": ['1.0.0'],
        "ponygirls.models.api/:#Busiest": ['1.0.0'],
        "ponygirls.models.api/:#Calls": ['1.0.0'],
        "ponygirls.models.api/:#Details": ['1.0.0'],
        "ponygirls.models.api/:#DurationSeries": ['1.0.0'],
        "ponygirls.models.api/:#DurationStats": ['1.0.0'],
        "ponygirls.models.api/:#Earlier": ['1.0.0'],
        "ponygirls.models.api/:#Embedding": ['1.0.0'],
        "ponygirls.models.api/:#Failure": ['1.0.0'],
        "ponygirls.models.api/:#History": ['1.0.0'],
        "ponygirls.models.api/:#Identity": ['1.0.0'],
        "ponygirls.models.api/:#IndexReading": ['1.0.0'],
        "ponygirls.models.api/:#IndexSeries": ['1.0.0'],
        "ponygirls.models.api/:#ManagementFailure": ['1.0.0'],
        "ponygirls.models.api/:#Manifest": ['1.0.0'],
        "ponygirls.models.api/:#Mark": ['1.0.0'],
        "ponygirls.models.api/:#Span": ['1.0.0'],
        "ponygirls.models.api/:#Summary": ['1.0.0'],
        "ponygirls.models.api/:#Totals": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Blabber": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Chronicle": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Haystack": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Manure": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Changed": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Declared": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Unverified": ['1.0.0'],
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Verified": ['1.0.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "ponygirls.models.api/:#Adoption": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Annotation": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Busiest": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Calls": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Details": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#DurationSeries": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#DurationStats": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Earlier": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Embedding": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Failure": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#History": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Identity": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#IndexReading": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#IndexSeries": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#ManagementFailure": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Manifest": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Mark": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Span": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Summary": { '1.0.0': 'identical' },
        "ponygirls.models.api/:#Totals": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Blabber": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Chronicle": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Haystack": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Manure": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Changed": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Declared": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Unverified": { '1.0.0': 'identical' },
        "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Verified": { '1.0.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainPonygirlsModelsApiV1_0_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainPonygirlsModelsApiV1_0_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainPonygirlsModelsApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('ponygirls.models.api', '1.0.0'),
            () => new DomainPonygirlsModelsApiV1_0_0JsonCodecs(),
            () => new DomainPonygirlsModelsApiV1_0_0UebaCodecs(),
            () => new DomainPonygirlsModelsApiV1_0_0Conversions(),
            () => new DomainPonygirlsModelsApiV1_0_0Meta(),
        );
    }
}