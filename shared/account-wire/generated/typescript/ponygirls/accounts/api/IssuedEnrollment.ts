import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Enrollment, Enrollment_JsonCodec, Enrollment_UEBACodec} from './Enrollment.js'

export class IssuedEnrollment implements BaboonGeneratedLatest {
    private readonly _enrollment: Enrollment;
    private readonly _code: string;

    constructor(enrollment: Enrollment, code: string) {
        this._enrollment = enrollment
        this._code = code
    }

    public get enrollment(): Enrollment {
        return this._enrollment;
    }
    public get code(): string {
        return this._code;
    }

    public toJSON(): Record<string, unknown> {
        return {
            enrollment: this._enrollment,
            code: this._code
        };
    }

    public with(overrides: {enrollment?: Enrollment; code?: string}): IssuedEnrollment {
        return new IssuedEnrollment(
            'enrollment' in overrides ? overrides.enrollment! : this._enrollment,
            'code' in overrides ? overrides.code! : this._code
        );
    }

    public static fromPlain(obj: {enrollment: Enrollment; code: string}): IssuedEnrollment {
        return new IssuedEnrollment(
            obj.enrollment,
            obj.code
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssuedEnrollment.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssuedEnrollment.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssuedEnrollment'
    public baboonTypeIdentifier() {
        return IssuedEnrollment.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IssuedEnrollment.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IssuedEnrollment.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IssuedEnrollment.BaboonMinReaderVersions
    }
    public static jsonCodec(): IssuedEnrollment_JsonCodec {
        return IssuedEnrollment_JsonCodec.instance
    }
    public static binCodec(): IssuedEnrollment_UEBACodec {
        return IssuedEnrollment_UEBACodec.instance
    }
}

export class IssuedEnrollment_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IssuedEnrollment): unknown {
        if (this !== IssuedEnrollment_JsonCodec.lazyInstance.value) {
          return IssuedEnrollment_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "enrollment": Enrollment_JsonCodec.instance.encode(BaboonCodecContext.Default, value.enrollment),
            "code": value.code,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IssuedEnrollment {
        if (this !== IssuedEnrollment_JsonCodec .lazyInstance.value) {
            return IssuedEnrollment_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IssuedEnrollment (
            Enrollment_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["enrollment"]),
            obj["code"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssuedEnrollment_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssuedEnrollment_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssuedEnrollment'
    public baboonTypeIdentifier() {
        return IssuedEnrollment_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssuedEnrollment_JsonCodec())
    public static get instance(): IssuedEnrollment_JsonCodec {
        return IssuedEnrollment_JsonCodec.lazyInstance.value
    }
}

export class IssuedEnrollment_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IssuedEnrollment, writer: BaboonBinWriter): void {
        if (this !== IssuedEnrollment_UEBACodec.lazyInstance.value) {
            IssuedEnrollment_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Enrollment_UEBACodec.instance.encode(ctx, value.enrollment, buffer);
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
                BinTools.writeString(buffer, value.code);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Enrollment_UEBACodec.instance.encode(ctx, value.enrollment, writer);
            BinTools.writeString(writer, value.code);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IssuedEnrollment {
        if (this !== IssuedEnrollment_UEBACodec .lazyInstance.value) {
            return IssuedEnrollment_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const enrollment = Enrollment_UEBACodec.instance.decode(ctx, reader);
        const code = BinTools.readString(reader);
        return new IssuedEnrollment(
            enrollment,
            code,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssuedEnrollment_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssuedEnrollment_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssuedEnrollment'
    public baboonTypeIdentifier() {
        return IssuedEnrollment_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssuedEnrollment_UEBACodec())
    public static get instance(): IssuedEnrollment_UEBACodec {
        return IssuedEnrollment_UEBACodec.lazyInstance.value
    }
}