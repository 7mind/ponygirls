import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArtifactState, ArtifactState_JsonCodec, ArtifactState_UEBACodec} from './ArtifactState.js'
import {ManifestEntry, ManifestEntry_JsonCodec, ManifestEntry_UEBACodec} from './ManifestEntry.js'

export class Manifest implements BaboonGeneratedLatest {
    private readonly _artifactId: string;
    private readonly _state: ArtifactState;
    private readonly _files: Array<ManifestEntry>;

    constructor(artifactId: string, state: ArtifactState, files: Array<ManifestEntry>) {
        this._artifactId = artifactId
        this._state = state
        this._files = files
    }

    public get artifactId(): string {
        return this._artifactId;
    }
    public get state(): ArtifactState {
        return this._state;
    }
    public get files(): Array<ManifestEntry> {
        return this._files;
    }

    public toJSON(): Record<string, unknown> {
        return {
            artifactId: this._artifactId,
            state: this._state,
            files: this._files
        };
    }

    public with(overrides: {artifactId?: string; state?: ArtifactState; files?: Array<ManifestEntry>}): Manifest {
        return new Manifest(
            'artifactId' in overrides ? overrides.artifactId! : this._artifactId,
            'state' in overrides ? overrides.state! : this._state,
            'files' in overrides ? overrides.files! : this._files
        );
    }

    public static fromPlain(obj: {artifactId: string; state: ArtifactState; files: Array<ManifestEntry>}): Manifest {
        return new Manifest(
            obj.artifactId,
            obj.state,
            obj.files
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Manifest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Manifest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Manifest'
    public baboonTypeIdentifier() {
        return Manifest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Manifest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Manifest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Manifest.BaboonMinReaderVersions
    }
    public static jsonCodec(): Manifest_JsonCodec {
        return Manifest_JsonCodec.instance
    }
    public static binCodec(): Manifest_UEBACodec {
        return Manifest_UEBACodec.instance
    }
}

export class Manifest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Manifest): unknown {
        if (this !== Manifest_JsonCodec.lazyInstance.value) {
          return Manifest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "artifactId": value.artifactId,
            "state": ArtifactState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "files": Array.from(value.files).map(item => ManifestEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Manifest {
        if (this !== Manifest_JsonCodec .lazyInstance.value) {
            return Manifest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Manifest (
            obj["artifactId"] as string,
            ArtifactState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            (obj["files"] as unknown[]).map(item => ManifestEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Manifest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Manifest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Manifest'
    public baboonTypeIdentifier() {
        return Manifest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Manifest_JsonCodec())
    public static get instance(): Manifest_JsonCodec {
        return Manifest_JsonCodec.lazyInstance.value
    }
}

export class Manifest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Manifest, writer: BaboonBinWriter): void {
        if (this !== Manifest_UEBACodec.lazyInstance.value) {
            Manifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                ArtifactState_UEBACodec.instance.encode(ctx, value.state, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.files).length);
            for (const item of value.files) {
                ManifestEntry_UEBACodec.instance.encode(ctx, item, buffer);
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
            ArtifactState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                ManifestEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Manifest {
        if (this !== Manifest_UEBACodec .lazyInstance.value) {
            return Manifest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const state = ArtifactState_UEBACodec.instance.decode(ctx, reader);
        const files = Array.from({ length: BinTools.readCount(reader) }, () => ManifestEntry_UEBACodec.instance.decode(ctx, reader));
        return new Manifest(
            artifactId,
            state,
            files,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Manifest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Manifest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Manifest'
    public baboonTypeIdentifier() {
        return Manifest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Manifest_UEBACodec())
    public static get instance(): Manifest_UEBACodec {
        return Manifest_UEBACodec.lazyInstance.value
    }
}