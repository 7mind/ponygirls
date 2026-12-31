import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SourceFormat, SourceFormat_JsonCodec, SourceFormat_UEBACodec} from './SourceFormat.js'

export class SourceIdentity implements BaboonGeneratedLatest {
    private readonly _collectorNamespace: string;
    private readonly _discoveryRootId: string;
    private readonly _format: SourceFormat;
    private readonly _producerSessionId: string;
    private readonly _subagentId: string | undefined;

    constructor(collectorNamespace: string, discoveryRootId: string, format: SourceFormat, producerSessionId: string, subagentId: string | undefined) {
        this._collectorNamespace = collectorNamespace
        this._discoveryRootId = discoveryRootId
        this._format = format
        this._producerSessionId = producerSessionId
        this._subagentId = subagentId
    }

    public get collectorNamespace(): string {
        return this._collectorNamespace;
    }
    public get discoveryRootId(): string {
        return this._discoveryRootId;
    }
    public get format(): SourceFormat {
        return this._format;
    }
    public get producerSessionId(): string {
        return this._producerSessionId;
    }
    public get subagentId(): string | undefined {
        return this._subagentId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            collectorNamespace: this._collectorNamespace,
            discoveryRootId: this._discoveryRootId,
            format: this._format,
            producerSessionId: this._producerSessionId,
            subagentId: this._subagentId !== undefined ? this._subagentId : undefined
        };
    }

    public with(overrides: {collectorNamespace?: string; discoveryRootId?: string; format?: SourceFormat; producerSessionId?: string; subagentId?: string | undefined}): SourceIdentity {
        return new SourceIdentity(
            'collectorNamespace' in overrides ? overrides.collectorNamespace! : this._collectorNamespace,
            'discoveryRootId' in overrides ? overrides.discoveryRootId! : this._discoveryRootId,
            'format' in overrides ? overrides.format! : this._format,
            'producerSessionId' in overrides ? overrides.producerSessionId! : this._producerSessionId,
            'subagentId' in overrides ? overrides.subagentId! : this._subagentId
        );
    }

    public static fromPlain(obj: {collectorNamespace: string; discoveryRootId: string; format: SourceFormat; producerSessionId: string; subagentId: string | undefined}): SourceIdentity {
        return new SourceIdentity(
            obj.collectorNamespace,
            obj.discoveryRootId,
            obj.format,
            obj.producerSessionId,
            obj.subagentId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SourceIdentity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SourceIdentity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SourceIdentity'
    public baboonTypeIdentifier() {
        return SourceIdentity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return SourceIdentity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return SourceIdentity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return SourceIdentity.BaboonMinReaderVersions
    }
    public static jsonCodec(): SourceIdentity_JsonCodec {
        return SourceIdentity_JsonCodec.instance
    }
    public static binCodec(): SourceIdentity_UEBACodec {
        return SourceIdentity_UEBACodec.instance
    }
}

export class SourceIdentity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SourceIdentity): unknown {
        if (this !== SourceIdentity_JsonCodec.lazyInstance.value) {
          return SourceIdentity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "collectorNamespace": value.collectorNamespace,
            "discoveryRootId": value.discoveryRootId,
            "format": SourceFormat_JsonCodec.instance.encode(BaboonCodecContext.Default, value.format),
            "producerSessionId": value.producerSessionId,
            "subagentId": value.subagentId === undefined ? null : value.subagentId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SourceIdentity {
        if (this !== SourceIdentity_JsonCodec .lazyInstance.value) {
            return SourceIdentity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SourceIdentity (
            obj["collectorNamespace"] as string,
            obj["discoveryRootId"] as string,
            SourceFormat_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["format"]),
            obj["producerSessionId"] as string,
            obj["subagentId"] === undefined || obj["subagentId"] === null ? undefined : obj["subagentId"] === undefined || obj["subagentId"] === null ? undefined : obj["subagentId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SourceIdentity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SourceIdentity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SourceIdentity'
    public baboonTypeIdentifier() {
        return SourceIdentity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceIdentity_JsonCodec())
    public static get instance(): SourceIdentity_JsonCodec {
        return SourceIdentity_JsonCodec.lazyInstance.value
    }
}

export class SourceIdentity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SourceIdentity, writer: BaboonBinWriter): void {
        if (this !== SourceIdentity_UEBACodec.lazyInstance.value) {
            SourceIdentity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.collectorNamespace);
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
                BinTools.writeString(buffer, value.discoveryRootId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                SourceFormat_UEBACodec.instance.encode(ctx, value.format, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.producerSessionId);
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
                if (value.subagentId === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.subagentId);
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
            BinTools.writeString(writer, value.collectorNamespace);
            BinTools.writeString(writer, value.discoveryRootId);
            SourceFormat_UEBACodec.instance.encode(ctx, value.format, writer);
            BinTools.writeString(writer, value.producerSessionId);
            if (value.subagentId === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.subagentId);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SourceIdentity {
        if (this !== SourceIdentity_UEBACodec .lazyInstance.value) {
            return SourceIdentity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const collectorNamespace = BinTools.readString(reader);
        const discoveryRootId = BinTools.readString(reader);
        const format = SourceFormat_UEBACodec.instance.decode(ctx, reader);
        const producerSessionId = BinTools.readString(reader);
        const subagentId = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new SourceIdentity(
            collectorNamespace,
            discoveryRootId,
            format,
            producerSessionId,
            subagentId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SourceIdentity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SourceIdentity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SourceIdentity'
    public baboonTypeIdentifier() {
        return SourceIdentity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceIdentity_UEBACodec())
    public static get instance(): SourceIdentity_UEBACodec {
        return SourceIdentity_UEBACodec.lazyInstance.value
    }
}