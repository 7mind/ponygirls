import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ValueEntry, ValueEntry_JsonCodec, ValueEntry_UEBACodec} from './ValueEntry.js'

export class ArtifactValues implements BaboonGeneratedLatest {
    private readonly _artifactId: string;
    private readonly _editable: boolean;
    private readonly _revision: bigint;
    private readonly _updatedAt: string | undefined;
    private readonly _entries: Array<ValueEntry>;

    constructor(artifactId: string, editable: boolean, revision: bigint, updatedAt: string | undefined, entries: Array<ValueEntry>) {
        this._artifactId = artifactId
        this._editable = editable
        this._revision = revision
        this._updatedAt = updatedAt
        this._entries = entries
    }

    public get artifactId(): string {
        return this._artifactId;
    }
    public get editable(): boolean {
        return this._editable;
    }
    public get revision(): bigint {
        return this._revision;
    }
    public get updatedAt(): string | undefined {
        return this._updatedAt;
    }
    public get entries(): Array<ValueEntry> {
        return this._entries;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId,
            editable: this._editable,
            revision: this._revision,
            updatedAt: this._updatedAt !== undefined ? this._updatedAt : undefined,
            entries: this._entries
        };
    }

    public with(overrides: {artifactId?: string; editable?: boolean; revision?: bigint; updatedAt?: string | undefined; entries?: Array<ValueEntry>}): ArtifactValues {
        return new ArtifactValues(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId,
            'editable' in overrides ? overrides.editable! : this._editable,
            'revision' in overrides ? overrides.revision! : this._revision,
            'updatedAt' in overrides ? overrides.updatedAt! : this._updatedAt,
            'entries' in overrides ? overrides.entries! : this._entries
        );
    }

    public static fromPlain(obj: {artifactId: string; editable: boolean; revision: bigint; updatedAt: string | undefined; entries: Array<ValueEntry>}): ArtifactValues {
        return new ArtifactValues(
            obj.artifactId,
            obj.editable,
            obj.revision,
            obj.updatedAt,
            obj.entries
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ArtifactValues.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ArtifactValues.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ArtifactValues'
    public baboonTypeIdentifier() {
        return ArtifactValues.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ArtifactValues.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ArtifactValues.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ArtifactValues.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArtifactValues_JsonCodec {
        return ArtifactValues_JsonCodec.instance
    }
    public static binCodec(): ArtifactValues_UEBACodec {
        return ArtifactValues_UEBACodec.instance
    }
}

export class ArtifactValues_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArtifactValues): unknown {
        if (this !== ArtifactValues_JsonCodec.lazyInstance.value) {
          return ArtifactValues_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
            "editable": value.editable,
            "revision": value.revision.toString(),
            "updatedAt": value.updatedAt === undefined ? null : value.updatedAt,
            "entries": Array.from(value.entries).map(item => ValueEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArtifactValues {
        if (this !== ArtifactValues_JsonCodec .lazyInstance.value) {
            return ArtifactValues_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArtifactValues (
            obj["artifactId"] as string,
            obj["editable"] as boolean,
            BaboonJsonDecode.i64(obj["revision"]),
            obj["updatedAt"] === undefined || obj["updatedAt"] === null ? undefined : obj["updatedAt"] === undefined || obj["updatedAt"] === null ? undefined : obj["updatedAt"] as string,
            (obj["entries"] as unknown[]).map(item => ValueEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ArtifactValues_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ArtifactValues_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ArtifactValues'
    public baboonTypeIdentifier() {
        return ArtifactValues_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArtifactValues_JsonCodec())
    public static get instance(): ArtifactValues_JsonCodec {
        return ArtifactValues_JsonCodec.lazyInstance.value
    }
}

export class ArtifactValues_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArtifactValues, writer: BaboonBinWriter): void {
        if (this !== ArtifactValues_UEBACodec.lazyInstance.value) {
            ArtifactValues_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.artifactId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.editable);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.updatedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.updatedAt);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.entries).length);
            for (const item of value.entries) {
                ValueEntry_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.artifactId);
            BinTools.writeBool(writer, value.editable);
            BinTools.writeI64(writer, value.revision);
            if (value.updatedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.updatedAt);
            }
            BinTools.writeI32(writer, Array.from(value.entries).length);
            for (const item of value.entries) {
                ValueEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArtifactValues {
        if (this !== ArtifactValues_UEBACodec .lazyInstance.value) {
            return ArtifactValues_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const editable = BinTools.readBool(reader);
        const revision = BinTools.readI64(reader);
        const updatedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const entries = Array.from({ length: BinTools.readCount(reader) }, () => ValueEntry_UEBACodec.instance.decode(ctx, reader));
        return new ArtifactValues(
            artifactId,
            editable,
            revision,
            updatedAt,
            entries,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ArtifactValues_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ArtifactValues_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ArtifactValues'
    public baboonTypeIdentifier() {
        return ArtifactValues_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArtifactValues_UEBACodec())
    public static get instance(): ArtifactValues_UEBACodec {
        return ArtifactValues_UEBACodec.lazyInstance.value
    }
}