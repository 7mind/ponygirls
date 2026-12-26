import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {FindEvidenceKind, FindEvidenceKind_JsonCodec} from './FindEvidenceKind.js'
import {FindMark, FindMark_JsonCodec} from './FindMark.js'

export class FindEvidence implements BaboonGeneratedLatest {
    private readonly _kind: FindEvidenceKind;
    private readonly _field: string;
    private readonly _pointer: string;
    private readonly _revision: number;
    private readonly _excerpt: string;
    private readonly _cutBefore: boolean;
    private readonly _cutAfter: boolean;
    private readonly _marks: Array<FindMark>;

    constructor(kind: FindEvidenceKind, field: string, pointer: string, revision: number, excerpt: string, cutBefore: boolean, cutAfter: boolean, marks: Array<FindMark>) {
        this._kind = kind
        this._field = field
        this._pointer = pointer
        this._revision = revision
        this._excerpt = excerpt
        this._cutBefore = cutBefore
        this._cutAfter = cutAfter
        this._marks = marks
    }

    public get kind(): FindEvidenceKind {
        return this._kind;
    }
    public get field(): string {
        return this._field;
    }
    public get pointer(): string {
        return this._pointer;
    }
    public get revision(): number {
        return this._revision;
    }
    public get excerpt(): string {
        return this._excerpt;
    }
    public get cutBefore(): boolean {
        return this._cutBefore;
    }
    public get cutAfter(): boolean {
        return this._cutAfter;
    }
    public get marks(): Array<FindMark> {
        return this._marks;
    }

    public toJSON(): Record<string, unknown> {
        return {
            kind: this._kind,
            field: this._field,
            pointer: this._pointer,
            revision: this._revision,
            excerpt: this._excerpt,
            cutBefore: this._cutBefore,
            cutAfter: this._cutAfter,
            marks: this._marks
        };
    }

    public with(overrides: {kind?: FindEvidenceKind; field?: string; pointer?: string; revision?: number; excerpt?: string; cutBefore?: boolean; cutAfter?: boolean; marks?: Array<FindMark>}): FindEvidence {
        return new FindEvidence(
            'kind' in overrides ? overrides.kind! : this._kind,
            'field' in overrides ? overrides.field! : this._field,
            'pointer' in overrides ? overrides.pointer! : this._pointer,
            'revision' in overrides ? overrides.revision! : this._revision,
            'excerpt' in overrides ? overrides.excerpt! : this._excerpt,
            'cutBefore' in overrides ? overrides.cutBefore! : this._cutBefore,
            'cutAfter' in overrides ? overrides.cutAfter! : this._cutAfter,
            'marks' in overrides ? overrides.marks! : this._marks
        );
    }

    public static fromPlain(obj: {kind: FindEvidenceKind; field: string; pointer: string; revision: number; excerpt: string; cutBefore: boolean; cutAfter: boolean; marks: Array<FindMark>}): FindEvidence {
        return new FindEvidence(
            obj.kind,
            obj.field,
            obj.pointer,
            obj.revision,
            obj.excerpt,
            obj.cutBefore,
            obj.cutAfter,
            obj.marks
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindEvidence.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindEvidence.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindEvidence'
    public baboonTypeIdentifier() {
        return FindEvidence.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return FindEvidence.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return FindEvidence.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return FindEvidence.BaboonMinReaderVersions
    }
    public static jsonCodec(): FindEvidence_JsonCodec {
        return FindEvidence_JsonCodec.instance
    }
}

export class FindEvidence_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindEvidence): unknown {
        if (this !== FindEvidence_JsonCodec.lazyInstance.value) {
          return FindEvidence_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "kind": FindEvidenceKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "field": value.field,
            "pointer": value.pointer,
            "revision": value.revision,
            "excerpt": value.excerpt,
            "cutBefore": value.cutBefore,
            "cutAfter": value.cutAfter,
            "marks": Array.from(value.marks).map(item => FindMark_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindEvidence {
        if (this !== FindEvidence_JsonCodec .lazyInstance.value) {
            return FindEvidence_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindEvidence (
            FindEvidenceKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["field"] as string,
            obj["pointer"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            obj["excerpt"] as string,
            obj["cutBefore"] as boolean,
            obj["cutAfter"] as boolean,
            (obj["marks"] as unknown[]).map(item => FindMark_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindEvidence_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindEvidence_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindEvidence'
    public baboonTypeIdentifier() {
        return FindEvidence_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindEvidence_JsonCodec())
    public static get instance(): FindEvidence_JsonCodec {
        return FindEvidence_JsonCodec.lazyInstance.value
    }
}