import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {GraphRecord, GraphRecord_JsonCodec, GraphRecord_UEBACodec} from './GraphRecord.js'
import {PresentationManifest, PresentationManifest_JsonCodec, PresentationManifest_UEBACodec} from './PresentationManifest.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class PresentationPayload implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _generation: bigint;
    private readonly _targets: Array<Ref>;
    private readonly _records: Array<GraphRecord>;
    private readonly _sourceRefs: Array<Ref>;
    private readonly _manifest: PresentationManifest;

    constructor(scope: string, generation: bigint, targets: Array<Ref>, records: Array<GraphRecord>, sourceRefs: Array<Ref>, manifest: PresentationManifest) {
        this._scope = scope
        this._generation = generation
        this._targets = targets
        this._records = records
        this._sourceRefs = sourceRefs
        this._manifest = manifest
    }

    public get scope(): string {
        return this._scope;
    }
    public get generation(): bigint {
        return this._generation;
    }
    public get targets(): Array<Ref> {
        return this._targets;
    }
    public get records(): Array<GraphRecord> {
        return this._records;
    }
    public get sourceRefs(): Array<Ref> {
        return this._sourceRefs;
    }
    public get manifest(): PresentationManifest {
        return this._manifest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            generation: this._generation,
            targets: this._targets,
            records: this._records,
            sourceRefs: this._sourceRefs,
            manifest: this._manifest
        };
    }

    public with(overrides: {scope?: string; generation?: bigint; targets?: Array<Ref>; records?: Array<GraphRecord>; sourceRefs?: Array<Ref>; manifest?: PresentationManifest}): PresentationPayload {
        return new PresentationPayload(
            'scope' in overrides ? overrides.scope! : this._scope,
            'generation' in overrides ? overrides.generation! : this._generation,
            'targets' in overrides ? overrides.targets! : this._targets,
            'records' in overrides ? overrides.records! : this._records,
            'sourceRefs' in overrides ? overrides.sourceRefs! : this._sourceRefs,
            'manifest' in overrides ? overrides.manifest! : this._manifest
        );
    }

    public static fromPlain(obj: {scope: string; generation: bigint; targets: Array<Ref>; records: Array<GraphRecord>; sourceRefs: Array<Ref>; manifest: PresentationManifest}): PresentationPayload {
        return new PresentationPayload(
            obj.scope,
            obj.generation,
            obj.targets,
            obj.records,
            obj.sourceRefs,
            obj.manifest
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentationPayload.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentationPayload.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentationPayload'
    public baboonTypeIdentifier() {
        return PresentationPayload.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return PresentationPayload.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return PresentationPayload.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return PresentationPayload.BaboonMinReaderVersions
    }
    public static jsonCodec(): PresentationPayload_JsonCodec {
        return PresentationPayload_JsonCodec.instance
    }
    public static binCodec(): PresentationPayload_UEBACodec {
        return PresentationPayload_UEBACodec.instance
    }
}

export class PresentationPayload_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PresentationPayload): unknown {
        if (this !== PresentationPayload_JsonCodec.lazyInstance.value) {
          return PresentationPayload_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "generation": value.generation.toString(),
            "targets": Array.from(value.targets).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "records": Array.from(value.records).map(item => GraphRecord_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "sourceRefs": Array.from(value.sourceRefs).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "manifest": PresentationManifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.manifest),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PresentationPayload {
        if (this !== PresentationPayload_JsonCodec .lazyInstance.value) {
            return PresentationPayload_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PresentationPayload (
            obj["scope"] as string,
            BaboonJsonDecode.i64(obj["generation"]),
            (obj["targets"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["records"] as unknown[]).map(item => GraphRecord_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["sourceRefs"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            PresentationManifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["manifest"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentationPayload_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentationPayload_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentationPayload'
    public baboonTypeIdentifier() {
        return PresentationPayload_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentationPayload_JsonCodec())
    public static get instance(): PresentationPayload_JsonCodec {
        return PresentationPayload_JsonCodec.lazyInstance.value
    }
}

export class PresentationPayload_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PresentationPayload, writer: BaboonBinWriter): void {
        if (this !== PresentationPayload_UEBACodec.lazyInstance.value) {
            PresentationPayload_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.generation);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.targets).length);
            for (const item of value.targets) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.records).length);
            for (const item of value.records) {
                GraphRecord_UEBACodec.instance.encode(ctx, item, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.sourceRefs).length);
            for (const item of value.sourceRefs) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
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
                PresentationManifest_UEBACodec.instance.encode(ctx, value.manifest, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.scope);
            BinTools.writeI64(writer, value.generation);
            BinTools.writeI32(writer, Array.from(value.targets).length);
            for (const item of value.targets) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.records).length);
            for (const item of value.records) {
                GraphRecord_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.sourceRefs).length);
            for (const item of value.sourceRefs) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            PresentationManifest_UEBACodec.instance.encode(ctx, value.manifest, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PresentationPayload {
        if (this !== PresentationPayload_UEBACodec .lazyInstance.value) {
            return PresentationPayload_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const generation = BinTools.readI64(reader);
        const targets = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const records = Array.from({ length: BinTools.readCount(reader) }, () => GraphRecord_UEBACodec.instance.decode(ctx, reader));
        const sourceRefs = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const manifest = PresentationManifest_UEBACodec.instance.decode(ctx, reader);
        return new PresentationPayload(
            scope,
            generation,
            targets,
            records,
            sourceRefs,
            manifest,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return PresentationPayload_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return PresentationPayload_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#PresentationPayload'
    public baboonTypeIdentifier() {
        return PresentationPayload_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PresentationPayload_UEBACodec())
    public static get instance(): PresentationPayload_UEBACodec {
        return PresentationPayload_UEBACodec.lazyInstance.value
    }
}