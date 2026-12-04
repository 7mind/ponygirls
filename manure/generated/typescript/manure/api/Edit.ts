import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonInt64, Lazy} from '../../BaboonSharedRuntime.js'
import {ValueChange, ValueChange_JsonCodec} from './ValueChange.js'

export class Edit implements BaboonGeneratedLatest {
    private readonly _revision: bigint;
    private readonly _createdAt: string;
    private readonly _author: string | undefined;
    private readonly _change: ValueChange;

    constructor(revision: bigint, createdAt: string, author: string | undefined, change: ValueChange) {
        this._revision = revision
        this._createdAt = createdAt
        this._author = author
        this._change = change
    }

    public get revision(): bigint {
        return this._revision;
    }
    public get createdAt(): string {
        return this._createdAt;
    }
    public get author(): string | undefined {
        return this._author;
    }
    public get change(): ValueChange {
        return this._change;
    }

    public toJSON(): Record<string, unknown> {
        return {
            revision: this._revision,
            createdAt: this._createdAt,
            author: this._author !== undefined ? this._author : undefined,
            change: this._change
        };
    }

    public with(overrides: {revision?: bigint; createdAt?: string; author?: string | undefined; change?: ValueChange}): Edit {
        return new Edit(
            'revision' in overrides ? overrides.revision! : this._revision,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'author' in overrides ? overrides.author! : this._author,
            'change' in overrides ? overrides.change! : this._change
        );
    }

    public static fromPlain(obj: {revision: bigint; createdAt: string; author: string | undefined; change: ValueChange}): Edit {
        return new Edit(
            obj.revision,
            obj.createdAt,
            obj.author,
            obj.change
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Edit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Edit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Edit'
    public baboonTypeIdentifier() {
        return Edit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Edit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Edit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Edit.BaboonMinReaderVersions
    }
    public static jsonCodec(): Edit_JsonCodec {
        return Edit_JsonCodec.instance
    }
}

export class Edit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Edit): unknown {
        if (this !== Edit_JsonCodec.lazyInstance.value) {
          return Edit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "revision": value.revision.toString(),
            "createdAt": value.createdAt,
            "author": value.author === undefined ? null : value.author,
            "change": ValueChange_JsonCodec.instance.encode(BaboonCodecContext.Default, value.change),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Edit {
        if (this !== Edit_JsonCodec .lazyInstance.value) {
            return Edit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Edit (
            BaboonInt64.read(obj["revision"], "i64/u64"),
            obj["createdAt"] as string,
            obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"] as string,
            ValueChange_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["change"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Edit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Edit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Edit'
    public baboonTypeIdentifier() {
        return Edit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Edit_JsonCodec())
    public static get instance(): Edit_JsonCodec {
        return Edit_JsonCodec.lazyInstance.value
    }
}