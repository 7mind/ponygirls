import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Annotation implements BaboonGeneratedLatest {
    private readonly _model: string;
    private readonly _revision: string;
    private readonly _policy: string;
    private readonly _profileIdentity: string | undefined;

    constructor(model: string, revision: string, policy: string, profileIdentity: string | undefined) {
        this._model = model
        this._revision = revision
        this._policy = policy
        this._profileIdentity = profileIdentity
    }

    public get model(): string {
        return this._model;
    }
    public get revision(): string {
        return this._revision;
    }
    public get policy(): string {
        return this._policy;
    }
    public get profileIdentity(): string | undefined {
        return this._profileIdentity;
    }

    public toJSON(): Record<string, unknown> {
        return {
            model: this._model,
            revision: this._revision,
            policy: this._policy,
            profileIdentity: this._profileIdentity !== undefined ? this._profileIdentity : undefined
        };
    }

    public with(overrides: {model?: string; revision?: string; policy?: string; profileIdentity?: string | undefined}): Annotation {
        return new Annotation(
            'model' in overrides ? overrides.model! : this._model,
            'revision' in overrides ? overrides.revision! : this._revision,
            'policy' in overrides ? overrides.policy! : this._policy,
            'profileIdentity' in overrides ? overrides.profileIdentity! : this._profileIdentity
        );
    }

    public static fromPlain(obj: {model: string; revision: string; policy: string; profileIdentity: string | undefined}): Annotation {
        return new Annotation(
            obj.model,
            obj.revision,
            obj.policy,
            obj.profileIdentity
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Annotation.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Annotation.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Annotation'
    public baboonTypeIdentifier() {
        return Annotation.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Annotation.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Annotation.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Annotation.BaboonMinReaderVersions
    }
    public static jsonCodec(): Annotation_JsonCodec {
        return Annotation_JsonCodec.instance
    }
    public static binCodec(): Annotation_UEBACodec {
        return Annotation_UEBACodec.instance
    }
}

export class Annotation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Annotation): unknown {
        if (this !== Annotation_JsonCodec.lazyInstance.value) {
          return Annotation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "model": value.model,
            "revision": value.revision,
            "policy": value.policy,
            "profileIdentity": value.profileIdentity === undefined ? null : value.profileIdentity,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Annotation {
        if (this !== Annotation_JsonCodec .lazyInstance.value) {
            return Annotation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Annotation (
            obj["model"] as string,
            obj["revision"] as string,
            obj["policy"] as string,
            obj["profileIdentity"] === undefined || obj["profileIdentity"] === null ? undefined : obj["profileIdentity"] === undefined || obj["profileIdentity"] === null ? undefined : obj["profileIdentity"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Annotation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Annotation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Annotation'
    public baboonTypeIdentifier() {
        return Annotation_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Annotation_JsonCodec())
    public static get instance(): Annotation_JsonCodec {
        return Annotation_JsonCodec.lazyInstance.value
    }
}

export class Annotation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Annotation, writer: BaboonBinWriter): void {
        if (this !== Annotation_UEBACodec.lazyInstance.value) {
            Annotation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.model);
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
                BinTools.writeString(buffer, value.revision);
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
                BinTools.writeString(buffer, value.policy);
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
                if (value.profileIdentity === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.profileIdentity);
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
            BinTools.writeString(writer, value.model);
            BinTools.writeString(writer, value.revision);
            BinTools.writeString(writer, value.policy);
            if (value.profileIdentity === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.profileIdentity);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Annotation {
        if (this !== Annotation_UEBACodec .lazyInstance.value) {
            return Annotation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const model = BinTools.readString(reader);
        const revision = BinTools.readString(reader);
        const policy = BinTools.readString(reader);
        const profileIdentity = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Annotation(
            model,
            revision,
            policy,
            profileIdentity,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Annotation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Annotation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Annotation'
    public baboonTypeIdentifier() {
        return Annotation_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Annotation_UEBACodec())
    public static get instance(): Annotation_UEBACodec {
        return Annotation_UEBACodec.lazyInstance.value
    }
}