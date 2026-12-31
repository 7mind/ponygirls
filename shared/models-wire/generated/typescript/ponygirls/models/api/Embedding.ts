import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Adoption, Adoption_JsonCodec, Adoption_UEBACodec} from './Adoption.js'
import {Earlier, Earlier_JsonCodec, Earlier_UEBACodec} from './Earlier.js'
import {Identity, Identity_JsonCodec, Identity_UEBACodec} from './Identity.js'
import {Manifest, Manifest_JsonCodec, Manifest_UEBACodec} from './Manifest.js'

export class Embedding implements BaboonGeneratedLatest {
    private readonly _manifest: Manifest;
    private readonly _source: string;
    private readonly _identity: Identity;
    private readonly _rebuilding: boolean | undefined;
    private readonly _adopted: Adoption | undefined;
    private readonly _earlier: Array<Earlier>;
    private readonly _earlierTruncated: boolean | undefined;

    constructor(manifest: Manifest, source: string, identity: Identity, rebuilding: boolean | undefined, adopted: Adoption | undefined, earlier: Array<Earlier>, earlierTruncated: boolean | undefined) {
        this._manifest = manifest
        this._source = source
        this._identity = identity
        this._rebuilding = rebuilding
        this._adopted = adopted
        this._earlier = earlier
        this._earlierTruncated = earlierTruncated
    }

    public get manifest(): Manifest {
        return this._manifest;
    }
    public get source(): string {
        return this._source;
    }
    public get identity(): Identity {
        return this._identity;
    }
    public get rebuilding(): boolean | undefined {
        return this._rebuilding;
    }
    public get adopted(): Adoption | undefined {
        return this._adopted;
    }
    public get earlier(): Array<Earlier> {
        return this._earlier;
    }
    public get earlierTruncated(): boolean | undefined {
        return this._earlierTruncated;
    }

    public toJSON(): Record<string, unknown> {
        return {
            manifest: this._manifest,
            source: this._source,
            identity: this._identity,
            rebuilding: this._rebuilding !== undefined ? this._rebuilding : undefined,
            adopted: this._adopted !== undefined ? this._adopted : undefined,
            earlier: this._earlier,
            earlierTruncated: this._earlierTruncated !== undefined ? this._earlierTruncated : undefined
        };
    }

    public with(overrides: {manifest?: Manifest; source?: string; identity?: Identity; rebuilding?: boolean | undefined; adopted?: Adoption | undefined; earlier?: Array<Earlier>; earlierTruncated?: boolean | undefined}): Embedding {
        return new Embedding(
            'manifest' in overrides ? overrides.manifest! : this._manifest,
            'source' in overrides ? overrides.source! : this._source,
            'identity' in overrides ? overrides.identity! : this._identity,
            'rebuilding' in overrides ? overrides.rebuilding! : this._rebuilding,
            'adopted' in overrides ? overrides.adopted! : this._adopted,
            'earlier' in overrides ? overrides.earlier! : this._earlier,
            'earlierTruncated' in overrides ? overrides.earlierTruncated! : this._earlierTruncated
        );
    }

    public static fromPlain(obj: {manifest: Manifest; source: string; identity: Identity; rebuilding: boolean | undefined; adopted: Adoption | undefined; earlier: Array<Earlier>; earlierTruncated: boolean | undefined}): Embedding {
        return new Embedding(
            obj.manifest,
            obj.source,
            obj.identity,
            obj.rebuilding,
            obj.adopted,
            obj.earlier,
            obj.earlierTruncated
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Embedding.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Embedding.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Embedding'
    public baboonTypeIdentifier() {
        return Embedding.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Embedding.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Embedding.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Embedding.BaboonMinReaderVersions
    }
    public static jsonCodec(): Embedding_JsonCodec {
        return Embedding_JsonCodec.instance
    }
    public static binCodec(): Embedding_UEBACodec {
        return Embedding_UEBACodec.instance
    }
}

export class Embedding_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Embedding): unknown {
        if (this !== Embedding_JsonCodec.lazyInstance.value) {
          return Embedding_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "manifest": Manifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.manifest),
            "source": value.source,
            "identity": Identity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.identity),
            "rebuilding": value.rebuilding === undefined ? null : value.rebuilding,
            "adopted": value.adopted === undefined ? null : Adoption_JsonCodec.instance.encode(BaboonCodecContext.Default, value.adopted),
            "earlier": Array.from(value.earlier).map(item => Earlier_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "earlierTruncated": value.earlierTruncated === undefined ? null : value.earlierTruncated,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Embedding {
        if (this !== Embedding_JsonCodec .lazyInstance.value) {
            return Embedding_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Embedding (
            Manifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["manifest"]),
            obj["source"] as string,
            Identity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["identity"]),
            obj["rebuilding"] === undefined || obj["rebuilding"] === null ? undefined : obj["rebuilding"] === undefined || obj["rebuilding"] === null ? undefined : obj["rebuilding"] as boolean,
            obj["adopted"] === undefined || obj["adopted"] === null ? undefined : obj["adopted"] === undefined || obj["adopted"] === null ? undefined : Adoption_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["adopted"]),
            (obj["earlier"] as unknown[]).map(item => Earlier_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["earlierTruncated"] === undefined || obj["earlierTruncated"] === null ? undefined : obj["earlierTruncated"] === undefined || obj["earlierTruncated"] === null ? undefined : obj["earlierTruncated"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Embedding_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Embedding_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Embedding'
    public baboonTypeIdentifier() {
        return Embedding_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Embedding_JsonCodec())
    public static get instance(): Embedding_JsonCodec {
        return Embedding_JsonCodec.lazyInstance.value
    }
}

export class Embedding_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Embedding, writer: BaboonBinWriter): void {
        if (this !== Embedding_UEBACodec.lazyInstance.value) {
            Embedding_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Manifest_UEBACodec.instance.encode(ctx, value.manifest, buffer);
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
                BinTools.writeString(buffer, value.source);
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
                Identity_UEBACodec.instance.encode(ctx, value.identity, buffer);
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
                if (value.rebuilding === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.rebuilding);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.adopted === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Adoption_UEBACodec.instance.encode(ctx, value.adopted, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.earlier).length);
            for (const item of value.earlier) {
                Earlier_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.earlierTruncated === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.earlierTruncated);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Manifest_UEBACodec.instance.encode(ctx, value.manifest, writer);
            BinTools.writeString(writer, value.source);
            Identity_UEBACodec.instance.encode(ctx, value.identity, writer);
            if (value.rebuilding === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.rebuilding);
            }
            if (value.adopted === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Adoption_UEBACodec.instance.encode(ctx, value.adopted, writer);
            }
            BinTools.writeI32(writer, Array.from(value.earlier).length);
            for (const item of value.earlier) {
                Earlier_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.earlierTruncated === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.earlierTruncated);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Embedding {
        if (this !== Embedding_UEBACodec .lazyInstance.value) {
            return Embedding_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const manifest = Manifest_UEBACodec.instance.decode(ctx, reader);
        const source = BinTools.readString(reader);
        const identity = Identity_UEBACodec.instance.decode(ctx, reader);
        const rebuilding = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        const adopted = (!BinTools.readBool(reader) ? undefined : Adoption_UEBACodec.instance.decode(ctx, reader));
        const earlier = Array.from({ length: BinTools.readCount(reader) }, () => Earlier_UEBACodec.instance.decode(ctx, reader));
        const earlierTruncated = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        return new Embedding(
            manifest,
            source,
            identity,
            rebuilding,
            adopted,
            earlier,
            earlierTruncated,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Embedding_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Embedding_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Embedding'
    public baboonTypeIdentifier() {
        return Embedding_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Embedding_UEBACodec())
    public static get instance(): Embedding_UEBACodec {
        return Embedding_UEBACodec.lazyInstance.value
    }
}