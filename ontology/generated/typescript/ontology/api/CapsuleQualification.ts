import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CapsuleQualificationCode, CapsuleQualificationCode_JsonCodec, CapsuleQualificationCode_UEBACodec} from './CapsuleQualificationCode.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class CapsuleQualification implements BaboonGeneratedLatest {
    private readonly _code: CapsuleQualificationCode;
    private readonly _subjects: Array<Ref>;

    constructor(code: CapsuleQualificationCode, subjects: Array<Ref>) {
        this._code = code
        this._subjects = subjects
    }

    public get code(): CapsuleQualificationCode {
        return this._code;
    }
    public get subjects(): Array<Ref> {
        return this._subjects;
    }

    public toJSON(): Record<string, unknown> {
        return {
            code: this._code,
            subjects: this._subjects
        };
    }

    public with(overrides: {code?: CapsuleQualificationCode; subjects?: Array<Ref>}): CapsuleQualification {
        return new CapsuleQualification(
            'code' in overrides ? overrides.code! : this._code,
            'subjects' in overrides ? overrides.subjects! : this._subjects
        );
    }

    public static fromPlain(obj: {code: CapsuleQualificationCode; subjects: Array<Ref>}): CapsuleQualification {
        return new CapsuleQualification(
            obj.code,
            obj.subjects
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleQualification.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleQualification.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleQualification'
    public baboonTypeIdentifier() {
        return CapsuleQualification.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CapsuleQualification.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CapsuleQualification.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CapsuleQualification.BaboonMinReaderVersions
    }
    public static jsonCodec(): CapsuleQualification_JsonCodec {
        return CapsuleQualification_JsonCodec.instance
    }
    public static binCodec(): CapsuleQualification_UEBACodec {
        return CapsuleQualification_UEBACodec.instance
    }
}

export class CapsuleQualification_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleQualification): unknown {
        if (this !== CapsuleQualification_JsonCodec.lazyInstance.value) {
          return CapsuleQualification_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "code": CapsuleQualificationCode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.code),
            "subjects": Array.from(value.subjects).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CapsuleQualification {
        if (this !== CapsuleQualification_JsonCodec .lazyInstance.value) {
            return CapsuleQualification_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CapsuleQualification (
            CapsuleQualificationCode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["code"]),
            (obj["subjects"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleQualification_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleQualification_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleQualification'
    public baboonTypeIdentifier() {
        return CapsuleQualification_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleQualification_JsonCodec())
    public static get instance(): CapsuleQualification_JsonCodec {
        return CapsuleQualification_JsonCodec.lazyInstance.value
    }
}

export class CapsuleQualification_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleQualification, writer: BaboonBinWriter): void {
        if (this !== CapsuleQualification_UEBACodec.lazyInstance.value) {
            CapsuleQualification_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                CapsuleQualificationCode_UEBACodec.instance.encode(ctx, value.code, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.subjects).length);
            for (const item of value.subjects) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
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
            CapsuleQualificationCode_UEBACodec.instance.encode(ctx, value.code, writer);
            BinTools.writeI32(writer, Array.from(value.subjects).length);
            for (const item of value.subjects) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CapsuleQualification {
        if (this !== CapsuleQualification_UEBACodec .lazyInstance.value) {
            return CapsuleQualification_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = CapsuleQualificationCode_UEBACodec.instance.decode(ctx, reader);
        const subjects = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        return new CapsuleQualification(
            code,
            subjects,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleQualification_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleQualification_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleQualification'
    public baboonTypeIdentifier() {
        return CapsuleQualification_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleQualification_UEBACodec())
    public static get instance(): CapsuleQualification_UEBACodec {
        return CapsuleQualification_UEBACodec.lazyInstance.value
    }
}