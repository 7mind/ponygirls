import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonInt64, Lazy} from '../../BaboonSharedRuntime.js'
import {Edit, Edit_JsonCodec} from './Edit.js'

export class EditPage implements BaboonGeneratedLatest {
    private readonly _edits: Array<Edit>;
    private readonly _nextBefore: bigint | undefined;

    constructor(edits: Array<Edit>, nextBefore: bigint | undefined) {
        this._edits = edits
        this._nextBefore = nextBefore
    }

    public get edits(): Array<Edit> {
        return this._edits;
    }
    public get nextBefore(): bigint | undefined {
        return this._nextBefore;
    }

    public toJSON(): Record<string, unknown> {
        return {
            edits: this._edits,
            nextBefore: this._nextBefore !== undefined ? this._nextBefore : undefined
        };
    }

    public with(overrides: {edits?: Array<Edit>; nextBefore?: bigint | undefined}): EditPage {
        return new EditPage(
            'edits' in overrides ? overrides.edits! : this._edits,
            'nextBefore' in overrides ? overrides.nextBefore! : this._nextBefore
        );
    }

    public static fromPlain(obj: {edits: Array<Edit>; nextBefore: bigint | undefined}): EditPage {
        return new EditPage(
            obj.edits,
            obj.nextBefore
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EditPage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return EditPage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#EditPage'
    public baboonTypeIdentifier() {
        return EditPage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return EditPage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return EditPage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return EditPage.BaboonMinReaderVersions
    }
    public static jsonCodec(): EditPage_JsonCodec {
        return EditPage_JsonCodec.instance
    }
}

export class EditPage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: EditPage): unknown {
        if (this !== EditPage_JsonCodec.lazyInstance.value) {
          return EditPage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "edits": Array.from(value.edits).map(item => Edit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "nextBefore": value.nextBefore === undefined ? null : value.nextBefore.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): EditPage {
        if (this !== EditPage_JsonCodec .lazyInstance.value) {
            return EditPage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new EditPage (
            (obj["edits"] as unknown[]).map(item => Edit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : BaboonInt64.read(obj["nextBefore"], "i64/u64"),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EditPage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return EditPage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#EditPage'
    public baboonTypeIdentifier() {
        return EditPage_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EditPage_JsonCodec())
    public static get instance(): EditPage_JsonCodec {
        return EditPage_JsonCodec.lazyInstance.value
    }
}